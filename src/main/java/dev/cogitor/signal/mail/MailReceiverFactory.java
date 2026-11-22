package dev.cogitor.signal.mail;

import dev.cogitor.signal.config.AppProperties;
import dev.cogitor.signal.domain.MailAccount;
import dev.cogitor.signal.repository.AccountRepository;
import dev.cogitor.signal.repository.MailboxStateRepository;
import jakarta.mail.Authenticator;
import jakarta.mail.Folder;
import jakarta.mail.FolderClosedException;
import jakarta.mail.MessagingException;
import jakarta.mail.PasswordAuthentication;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.StoreClosedException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.integration.mail.inbound.AbstractMailReceiver;
import org.springframework.integration.mail.inbound.ImapMailReceiver;
import org.springframework.integration.mail.inbound.Pop3MailReceiver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;

/**
 * Builds Spring Integration receivers for an account.
 *
 * <p>Credentials are never embedded into the store URL (special characters would break URL parsing);
 * they are supplied through a {@link Session} authenticator plus the {@code mail.<protocol>.user} property.
 *
 * <p>Both receivers are wrapped so that every poll leaves a trace on the account: a success moves the mailbox
 * marker forward, a failure stores which folder broke and why. A connection the server dropped halfways through
 * a poll is asked once more before it is reported, which is what {@link #poll} is for.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MailReceiverFactory {

    /** Frames of a cause chain worth storing: below that depth the text repeats itself rather than explain. */
    private static final int CHAIN_LIMIT = 4;

    /** Upper bound of the {@code last_error} column, so one broken server cannot fill the database. */
    private static final int ERROR_LIMIT = 480;

    private final PasswordCipher cipher;
    private final AccountRepository accounts;
    private final MailboxStateRepository mailboxStates;
    private final AppProperties properties;
    private final BeanFactory beanFactory;

    public String password(MailAccount account) {
        return cipher.decrypt(account.secretCipher());
    }

    public ImapMailReceiver imap(MailAccount account, String mailbox) {
        String scheme = scheme(account);
        String url = "%s://%s:%d/%s".formatted(scheme, account.host(), account.port(), mailbox);
        ImapMailReceiver receiver = new ImapMailReceiver(url) {
            @Override
            public Object[] receive() throws MessagingException {
                return poll(account, mailbox, () -> super.receive());
            }
        };
        receiver.setJavaMailProperties(javaMailProperties(account, scheme));
        receiver.setJavaMailAuthenticator(authenticator(account));
        receiver.setSimpleContent(false);
        receiver.setMaxFetchSize(fetchSize(account));
        receiver.setShouldMarkMessagesAsRead(account.postAction() == MailAccount.PostAction.MARK_SEEN);
        receiver.setShouldDeleteMessages(account.postAction() == MailAccount.PostAction.DELETE);
        receiver.setSearchTermStrategy(new IncrementalSearchStrategy(account.id(), mailbox, mailboxStates,
                properties.mail().initialLookbackDays()));
        initialize(receiver);
        log.debug("Built IMAP receiver for account {} mailbox {}", account.name(), mailbox);
        return receiver;
    }

    public Pop3MailReceiver pop3(MailAccount account) {
        String scheme = scheme(account);
        String url = "%s://%s:%d/INBOX".formatted(scheme, account.host(), account.port());
        Pop3MailReceiver receiver = new Pop3MailReceiver(url) {
            @Override
            public Object[] receive() throws MessagingException {
                return poll(account, "INBOX", () -> super.receive());
            }
        };
        receiver.setJavaMailProperties(javaMailProperties(account, scheme));
        receiver.setJavaMailAuthenticator(authenticator(account));
        receiver.setMaxFetchSize(fetchSize(account));
        receiver.setShouldDeleteMessages(account.postAction() == MailAccount.PostAction.DELETE);
        initialize(receiver);
        return receiver;
    }

    /**
     * Per-account batch size, falling back to {@code signalbox.mail.fetch-max-messages} when the account
     * leaves it empty. Both receivers stream message by message, so this bounds one poll rather than memory.
     */
    private int fetchSize(MailAccount account) {
        return account.readBatchSize() > 0 ? account.readBatchSize() : properties.mail().fetchMaxMessages();
    }

    /**
     * One poll of one folder, with its outcome recorded on the account.
     *
     * <p>A connection that dies while a body is being copied is asked once more, because the question was never
     * answered rather than refused: the server dropped the socket, expunged the folder under the fetch, or
     * kicked a session a previous start of this application left behind. The second call opens a new connection
     * - which is also what every later scheduled poll does, so the retry only moves that recovery one step
     * earlier instead of adding a mechanism. Retrying costs nothing in the archive either: the first attempt
     * never delivers anything (the exception leaves {@code receive()} before the flow sees a message), and
     * ingest dedupes by the sha256 of the message anyway.
     *
     * <p>Anything else fails on the spot and is stored as the account error, because a refused login or a
     * missing folder is a thing to fix, not a thing a second attempt makes better.
     */
    Object[] poll(MailAccount account, String mailbox, Fetch attempt) throws MessagingException {
        try {
            return recordSuccess(account, mailbox, attempt.get());
        } catch (MessagingException | RuntimeException failure) {
            if (!isConnectionDrop(failure)) {
                reportFailure(account.id(), mailbox, failure);
                throw failure;
            }
            log.warn("Connection to {} folder '{}' dropped, polling it once more: {}",
                    account.host(), mailbox, describe(failure));
            try {
                return recordSuccess(account, mailbox, attempt.get());
            } catch (MessagingException | RuntimeException again) {
                again.addSuppressed(failure);
                reportFailure(account.id(), mailbox, again);
                throw again;
            }
        }
    }

    private Object[] recordSuccess(MailAccount account, String mailbox, Object[] received) {
        Instant now = Instant.now();
        accounts.markSuccess(account.id(), now);
        mailboxStates.upsert(account.id(), mailbox, null, null, now);
        return received;
    }

    /**
     * Whether a failure says "the connection did not survive" rather than "the server answered". A dropped
     * socket always leaves an {@link IOException} somewhere below the mail exception - {@code EOFException},
     * {@code SocketException}, a read timeout, a broken TLS record - and the mail API adds
     * {@link FolderClosedException} and {@link StoreClosedException} for a folder or store it lost on the way.
     */
    static boolean isConnectionDrop(Throwable failure) {
        for (Throwable current = failure; current != null; ) {
            if (current instanceof IOException || current instanceof FolderClosedException
                    || current instanceof StoreClosedException) {
                return true;
            }
            Throwable cause = current.getCause();
            current = cause == current ? null : cause;
        }
        return false;
    }

    /**
     * One attempt at the folder. It is the {@code super.receive()} of the receiver itself, handed over rather
     * than called here, because calling the receiver again would re-enter this wrapper.
     */
    @FunctionalInterface
    interface Fetch {

        Object[] get() throws MessagingException;
    }

    /**
     * Records a failed poll on the account. The mailbox belongs in the stored text: one account is polled folder
     * by folder while its error is a single field, and an operator reading {@code FolderClosedException} without
     * knowing which folder was closed has nothing to act on.
     */
    private void reportFailure(long accountId, String mailbox, Exception failure) {
        accounts.markFailure(accountId, Instant.now(), mailbox + ": " + describe(failure));
    }

    /**
     * A receiver built outside an integration flow never goes through the container lifecycle, and its
     * {@code onInit()} is what sets the folder open mode to {@code READ_WRITE}, defaults
     * {@code mail.<protocol>.peek} to {@code true} and prepares the idle scheduler. Without it the first
     * flag update on IMAP fails with "Mailbox selected read only". The bean factory is required by
     * {@code IntegrationObjectSupport#afterPropertiesSet} to look up the integration global properties.
     */
    private void initialize(AbstractMailReceiver receiver) {
        receiver.setBeanFactory(beanFactory);
        receiver.afterPropertiesSet();
    }

    /**
     * Opens and closes a store to validate the configured credentials and every mailbox the account polls.
     *
     * <p>The folders belong in a connection test because a mailbox the server will not hand over breaks every
     * later poll, and a bare connect never notices - the account keeps reporting a failure nobody asked about.
     */
    public ConnectionTest test(MailAccount account) {
        String scheme = scheme(account);
        Session session = Session.getInstance(javaMailProperties(account, scheme), authenticator(account));
        Store store = null;
        try {
            store = session.getStore(scheme);
            store.connect(account.host(), account.port(), account.username(), password(account));
            List<String> problems = mailboxProblems(store, account);
            if (!problems.isEmpty()) {
                return new ConnectionTest(false, String.join("; ", problems));
            }
            return new ConnectionTest(true, "Connected to %s [%s]"
                    .formatted(store.getURLName(), String.join(", ", account.mailboxes())));
        } catch (Exception e) {
            return new ConnectionTest(false, describe(e));
        } finally {
            if (store != null) {
                try {
                    store.close();
                } catch (MessagingException e) {
                    log.debug("Unable to close store", e);
                }
            }
        }
    }

    /**
     * The mailbox names the server offers, so a mailbox list can be filled in from reality instead of from
     * guesses. POP3 has no folders and is answered without contacting the server.
     */
    public List<String> folders(MailAccount account) throws MessagingException {
        if (!account.isImap()) {
            return List.of("INBOX");
        }
        String scheme = scheme(account);
        Session session = Session.getInstance(javaMailProperties(account, scheme), authenticator(account));
        try (Store store = session.getStore(scheme)) {
            store.connect(account.host(), account.port(), account.username(), password(account));
            List<String> names = new ArrayList<>();
            for (Folder folder : store.getDefaultFolder().list("*")) {
                names.add(folder.getFullName());
            }
            names.sort(Comparator.naturalOrder());
            return List.copyOf(names);
        }
    }

    /**
     * Every configured mailbox checked the way a poll checks it: the name looked up on the server and the folder
     * opened read only, then closed again. The two are separate questions - a folder that exists but cannot be
     * selected (a parent of a hierarchy, for instance) is as useless for polling as a name the server has never
     * heard of - and each gets its own verdict next to the name it belongs to.
     */
    private List<String> mailboxProblems(Store store, MailAccount account) {
        if (!account.isImap()) {
            return List.of();
        }
        List<String> problems = new ArrayList<>();
        for (String name : account.mailboxes()) {
            Folder folder = null;
            try {
                folder = store.getFolder(name);
                if (!folder.exists()) {
                    problems.add(name + ": missing");
                } else {
                    folder.open(Folder.READ_ONLY);
                }
            } catch (MessagingException | RuntimeException e) {
                problems.add(name + ": " + describe(e));
            } finally {
                if (folder != null) {
                    close(folder);
                }
            }
        }
        return problems;
    }

    private static void close(Folder folder) {
        try {
            if (folder.isOpen()) {
                folder.close(false);
            }
        } catch (MessagingException e) {
            log.debug("Unable to close folder {}", folder.getFullName(), e);
        }
    }

    /**
     * The store scheme of an account: the secured pair of the protocol when SSL is asked for, the plain one
     * otherwise, because STARTTLS is negotiated on the port of the unsecured protocol.
     */
    private static String scheme(MailAccount account) {
        return switch (account.security()) {
            case SSL -> account.isImap() ? "imaps" : "pop3s";
            case STARTTLS, NONE -> account.isImap() ? "imap" : "pop3";
        };
    }

    public record ConnectionTest(boolean success, String message) {
    }

    private Properties javaMailProperties(MailAccount account, String protocol) {
        Properties props = new Properties();
        props.put("mail.store.protocol", protocol);
        props.put("mail." + protocol + ".user", account.username());
        props.put("mail." + protocol + ".connectiontimeout", "15000");
        props.put("mail." + protocol + ".timeout", "60000");
        props.put("mail." + protocol + ".writetimeout", "15000");
        if (account.security() == MailAccount.SecurityMode.STARTTLS) {
            props.put("mail." + protocol + ".starttls.enable", "true");
            props.put("mail." + protocol + ".starttls.required", "true");
        }
        if (account.security() == MailAccount.SecurityMode.SSL) {
            props.put("mail." + protocol + ".ssl.enable", "true");
        }
        props.putAll(ExtraProperties.parse(account.extraProps()));
        return props;
    }

    private Authenticator authenticator(MailAccount account) {
        String password = password(account);
        return new Authenticator() {
            @Override
            protected PasswordAuthentication getPasswordAuthentication() {
                return new PasswordAuthentication(account.username(), password);
            }
        };
    }

    /**
     * A failure as it is stored on the account and as a connection test reports it.
     *
     * <p>The sentence that explains a mail failure is rarely where the exception was thrown:
     * {@code FolderClosedException} carries no text at all, and the answer of the server sits further out in the
     * chain. Printing one class name therefore threw the diagnosis away, so every frame up to
     * {@link #CHAIN_LIMIT} is named together with the text it has, and the nesting shows which frame caused
     * which. The result is cut at {@link #ERROR_LIMIT} because it lands in a database column.
     */
    public static String describe(Throwable throwable) {
        StringBuilder description = new StringBuilder();
        for (Throwable frame : chain(throwable)) {
            if (!description.isEmpty()) {
                description.append(" nested: ");
            }
            description.append(frame.getClass().getSimpleName());
            String message = frame.getMessage();
            if (message != null && !message.isBlank()) {
                description.append(": ").append(message.trim());
            }
        }
        return description.length() <= ERROR_LIMIT
                ? description.toString()
                : description.substring(0, ERROR_LIMIT) + "...";
    }

    /** The causes below an exception, stopping at a frame that refers to itself. */
    private static List<Throwable> chain(Throwable throwable) {
        List<Throwable> frames = new ArrayList<>(CHAIN_LIMIT);
        for (Throwable current = throwable; current != null && frames.size() < CHAIN_LIMIT; ) {
            frames.add(current);
            Throwable cause = current.getCause();
            current = cause == current ? null : cause;
        }
        return frames;
    }
}
