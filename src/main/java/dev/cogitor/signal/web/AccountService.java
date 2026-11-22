package dev.cogitor.signal.web;

import dev.cogitor.signal.domain.MailAccount;
import dev.cogitor.signal.i18n.MessageRef;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.mail.MailFlowRegistrar;
import dev.cogitor.signal.mail.MailPollService;
import dev.cogitor.signal.mail.MailReceiverFactory;
import dev.cogitor.signal.mail.PasswordCipher;
import dev.cogitor.signal.repository.AccountRepository;
import dev.cogitor.signal.util.Json;
import jakarta.mail.MessagingException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Account CRUD for the UI. Every write re-registers the account's polling flows so edits apply
 * without an application restart.
 */
@Service
@RequiredArgsConstructor
public class AccountService {

    private static final int DEFAULT_POLL_SECONDS = 300;
    private static final int DEFAULT_BATCH_SIZE = 50;

    /** One flow and therefore one held connection per mailbox; a server refuses an account that opens too many. */
    private static final int MAX_MAILBOXES = 20;
    private static final int MAX_MAILBOX_LENGTH = 100;

    /** Reserved by RFC 3501: a per cent is a LIST wildcard, a quote and a backslash are always specials. */
    private static final String MAILBOX_RESERVED = "%\"\\";

    private final AccountRepository accounts;
    private final PasswordCipher cipher;
    private final MailFlowRegistrar flows;
    private final MailPollService pollService;
    private final MailReceiverFactory receivers;
    private final UiText text;

    public List<MailAccount> findAll() {
        return accounts.findAll();
    }

    public MailAccount require(long id) {
        return accounts.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        text.of("error.account.notFound", id)));
    }

    public AccountForm formFor(long id) {
        return AccountForm.of(require(id));
    }

    /**
     * Field level checks; the returned map is keyed by form property so the controller can
     * forward it to a {@code BindingResult}.
     */
    public Map<String, MessageRef> validate(AccountForm form, boolean creating) {
        Map<String, MessageRef> errors = new LinkedHashMap<>();
        if (blank(form.getName())) {
            errors.put("name", MessageRef.of("field.account.nameRequired"));
        } else {
            accounts.findByName(form.getName().trim()).ifPresent(existing -> {
                if (form.getId() == null || !existing.id().equals(form.getId())) {
                    errors.put("name", MessageRef.of("field.account.nameDuplicate"));
                }
            });
        }
        if (blank(form.getHost())) {
            errors.put("host", MessageRef.of("field.account.hostRequired"));
        }
        if (blank(form.getUsername())) {
            errors.put("username", MessageRef.of("field.account.usernameRequired"));
        }
        if (creating && blank(form.getPassword())) {
            errors.put("password", MessageRef.of("field.account.passwordRequired"));
        }
        if (form.getProtocol() == null) {
            errors.put("protocol", MessageRef.of("field.account.protocolRequired"));
        }
        if (form.getSecurity() == null) {
            errors.put("security", MessageRef.of("field.account.securityRequired"));
        }
        if (form.getPort() != null && (form.getPort() < 1 || form.getPort() > 65535)) {
            errors.put("port", MessageRef.of("field.account.portRange"));
        }
        if (form.getPollIntervalSec() != null && form.getPollIntervalSec() < 30) {
            errors.put("pollIntervalSec", MessageRef.of("field.account.pollIntervalMin"));
        }
        if (form.getReadBatchSize() != null && (form.getReadBatchSize() < 1 || form.getReadBatchSize() > 1000)) {
            errors.put("readBatchSize", MessageRef.of("field.account.batchSizeRange"));
        }
        if (!blank(form.getExtraProps()) && !Json.isValidObject(form.getExtraProps())) {
            errors.put("extraProps", MessageRef.of("field.account.extraPropsJson"));
        }
        if (form.getProtocol() == MailAccount.Protocol.IMAP) {
            mailboxError(form.getMailboxList()).ifPresent(error -> errors.put("mailboxList", error));
        }
        return errors;
    }

    /**
     * A mailbox list is asked of the server on every poll, so an unusable name is reported while the operator
     * is still looking at the form instead of surfacing weeks later as a broken account. Only what the protocol
     * forbids is checked here: whether a legal name actually exists on the server is what the connection test
     * and {@link #listMailboxes(long)} are for, and a save must not depend on the network.
     */
    private static Optional<MessageRef> mailboxError(String mailboxList) {
        if (mailboxList == null || mailboxList.isBlank()) {
            return Optional.empty();
        }
        List<String> names = Arrays.stream(mailboxList.split(","))
                .map(String::trim)
                .filter(name -> !name.isEmpty())
                .toList();
        if (names.size() > MAX_MAILBOXES) {
            return Optional.of(MessageRef.of("field.account.mailboxTooMany", MAX_MAILBOXES));
        }
        if (names.stream().anyMatch(AccountService::isUnusableMailbox)) {
            return Optional.of(MessageRef.of("field.account.mailboxName", MAX_MAILBOX_LENGTH));
        }
        return Optional.empty();
    }

    private static boolean isUnusableMailbox(String name) {
        if (name.length() > MAX_MAILBOX_LENGTH) {
            return true;
        }
        for (int index = 0; index < name.length(); index++) {
            char symbol = name.charAt(index);
            if (symbol < 0x20 || symbol == 0x7F || MAILBOX_RESERVED.indexOf(symbol) >= 0) {
                return true;
            }
        }
        return false;
    }

    public long create(AccountForm form) {
        Instant now = Instant.now();
        MailAccount account = toAccount(null, form, cipher.encrypt(form.getPassword()), 0, now, now);
        long id = accounts.insert(account);
        flows.register(accounts.findById(id).orElseThrow());
        return id;
    }

    public void update(long id, AccountForm form) {
        MailAccount existing = require(id);
        String secret = blank(form.getPassword()) ? existing.secretCipher() : cipher.encrypt(form.getPassword());
        MailAccount updated = toAccount(id, form, secret, existing.version(), existing.createdAt(), existing.updatedAt());
        if (!accounts.update(updated)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, text.of("error.account.staleReload"));
        }
        flows.register(accounts.findById(id).orElseThrow());
    }

    public void delete(long id) {
        MailAccount existing = require(id);
        flows.unregister(id);
        accounts.delete(existing.id());
    }

    public boolean toggle(long id) {
        MailAccount existing = require(id);
        MailAccount toggled = existing.toBuilder()
                .enabled(!existing.enabled())
                .build();
        if (!accounts.update(toggled)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, text.of("error.account.stale"));
        }
        flows.register(accounts.findById(id).orElseThrow());
        return toggled.enabled();
    }

    public MailPollService.PollResult pollNow(long id) {
        return pollService.pollNow(require(id));
    }

    public MailReceiverFactory.ConnectionTest testConnection(long id) {
        return receivers.test(require(id));
    }

    /**
     * The mailboxes the server offers, for filling in a mailbox list from what really exists. A server that
     * cannot be reached is reported as a failure and never as an empty list: an empty list would read as
     * "this account has nothing to poll".
     */
    public List<String> listMailboxes(long id) {
        MailAccount account = require(id);
        try {
            return receivers.folders(account);
        } catch (MessagingException | RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    text.of("error.account.mailboxesUnavailable", account.name(),
                            MailReceiverFactory.describe(e)));
        }
    }

    private MailAccount toAccount(Long id, AccountForm form, String secretCipher, long version,
                                  Instant createdAt, Instant updatedAt) {
        int port = form.getPort() != null && form.getPort() > 0
                ? form.getPort()
                : MailAccount.defaultPort(form.getProtocol(), form.getSecurity());
        return new MailAccount(
                id,
                form.getName().trim(),
                form.getProtocol(),
                form.getHost().trim(),
                port,
                form.getUsername().trim(),
                secretCipher,
                form.getSecurity(),
                "PASSWORD",
                blank(form.getMailboxList()) ? null : form.getMailboxList().trim(),
                blank(form.getExtraProps()) ? "{}" : form.getExtraProps().trim(),
                form.getPollIntervalSec() == null ? DEFAULT_POLL_SECONDS : form.getPollIntervalSec(),
                form.getReadBatchSize() == null ? DEFAULT_BATCH_SIZE : form.getReadBatchSize(),
                form.getPostAction() == null ? MailAccount.PostAction.KEEP : form.getPostAction(),
                form.isEnabled(),
                null,
                null,
                null,
                createdAt,
                updatedAt,
                version);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
