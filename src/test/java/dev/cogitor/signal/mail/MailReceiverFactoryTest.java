package dev.cogitor.signal.mail;

import dev.cogitor.signal.domain.MailAccount;
import dev.cogitor.signal.repository.AccountRepository;
import dev.cogitor.signal.repository.MailboxStateRepository;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.FolderClosedException;
import jakarta.mail.MessagingException;
import jakarta.mail.StoreClosedException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * What a poll does when the server stops answering it.
 *
 * <p>Two decisions are checked here: which failures count as "the connection died" rather than "the server said
 * no", and what the account is told afterwards. The example chain below is the one a real Yandex poll produced -
 * Spring Integration wraps the mail exception, the mail API wraps the socket, and the sentence that explains the
 * failure sits three frames deep.
 *
 * <p>The other half of the class is the text an operator reads as the last error of an account: mail failures
 * arrive as a chain and the explaining sentence is rarely in the frame that is thrown -
 * {@code FolderClosedException} carries no text at all - so collapsing the chain to one class name, which this
 * code used to do, turned every such failure into the same unreadable word.
 */
class MailReceiverFactoryTest {

    private final AccountRepository accounts = mock(AccountRepository.class);
    private final MailboxStateRepository mailboxStates = mock(MailboxStateRepository.class);
    private final MailReceiverFactory factory =
            new MailReceiverFactory(null, accounts, mailboxStates, null, null);
    private final MailAccount account = MailAccount.builder().id(7L).host("imap.example").build();

    @Test
    void keepsEveryFrameOfTheChainAndTheMessageWhereItIs() {
        Exception closed = new FolderClosedException(null, null);
        Exception bye = new MessagingException("* BYE problems with connection", closed);
        Exception poll = new MessagingException("failure occurred while polling for mail", bye);

        assertThat(MailReceiverFactory.describe(poll))
                .isEqualTo("MessagingException: failure occurred while polling for mail"
                        + " nested: MessagingException: * BYE problems with connection"
                        + " nested: FolderClosedException");
    }

    @Test
    void aLoneExceptionStillNamesItselfEvenWithoutText() {
        assertThat(MailReceiverFactory.describe(new FolderClosedException(null, null)))
                .isEqualTo("FolderClosedException");
    }

    @Test
    void blankTextIsNotReportedAsAMessage() {
        assertThat(MailReceiverFactory.describe(new MessagingException("   "))).isEqualTo("MessagingException");
    }

    @Test
    void stopsAtACauseThatRefersToItself() {
        assertThat(MailReceiverFactory.describe(new Circular("loop"))).isEqualTo("Circular: loop");
    }

    /**
     * The text lands in a database column and is shown on the accounts page, so a server that answers with a
     * paragraph must not turn into one.
     */
    @Test
    void boundsTheStoredText() {
        String described = MailReceiverFactory.describe(new MessagingException("x".repeat(2_000)));

        assertThat(described).hasSizeLessThan(500).endsWith("...");
    }

    private static class Circular extends RuntimeException {

        Circular(String message) {
            super(message);
        }

        @Override
        public synchronized Throwable getCause() {
            return this;
        }
    }

    /**
     * A folder the server closed while a body was being copied: nothing was delivered, nothing was stored, and
     * the same question asked over a new connection is worth an answer.
     */
    @Test
    void recognisesAConnectionThatDiedMidCopyThroughItsWrappers() {
        MessagingException drop = new MessagingException("failure occurred while polling for mail",
                new MessagingException("IOException while copying message",
                        new IOException("jakarta.mail.FolderClosedException",
                                new FolderClosedException(null, null))));

        assertThat(MailReceiverFactory.isConnectionDrop(drop)).isTrue();
    }

    @Test
    void recognisesATimeoutAndAStoreThatWentAway() {
        assertThat(MailReceiverFactory.isConnectionDrop(
                new MessagingException("read", new SocketTimeoutException("Read timed out")))).isTrue();
        assertThat(MailReceiverFactory.isConnectionDrop(new StoreClosedException(null, "gone"))).isTrue();
    }

    /**
     * These are the failures an operator has to fix. Asking twice only delays the message and, for a server that
     * is refusing the login, costs an extra authentication.
     */
    @Test
    void doesNotRetryWhatTheServerAnswered() {
        assertThat(MailReceiverFactory.isConnectionDrop(new AuthenticationFailedException("auth failed")))
                .isFalse();
        assertThat(MailReceiverFactory.isConnectionDrop(new MessagingException("Folder does not exist")))
                .isFalse();
        assertThat(MailReceiverFactory.isConnectionDrop(new IllegalStateException("no connection yet")))
                .isFalse();
    }

    @Test
    void pollsOnceMoreAfterADropAndReportsOnlyTheSecondAttempt() throws Exception {
        Object[] received = new Object[] {"new mail"};
        MailReceiverFactory.Fetch attempt = mock(MailReceiverFactory.Fetch.class);
        when(attempt.get()).thenThrow(new FolderClosedException(null, null)).thenReturn(received);

        assertThat(factory.poll(account, "linkedin", attempt)).isSameAs(received);

        verify(attempt, times(2)).get();
        verify(accounts).markSuccess(eq(7L), any(Instant.class));
        verify(mailboxStates).upsert(eq(7L), eq("linkedin"), isNull(), isNull(), any(Instant.class));
        verify(accounts, never()).markFailure(anyLong(), any(), any());
    }

    @Test
    void givesUpAfterTheSecondDropButKeepsTheFirstFailureInTheTrace() throws Exception {
        MailReceiverFactory.Fetch attempt = mock(MailReceiverFactory.Fetch.class);
        when(attempt.get()).thenThrow(new FolderClosedException(null, "first"),
                new StoreClosedException(null, "second"));

        assertThatThrownBy(() -> factory.poll(account, "linkedin", attempt))
                .isInstanceOf(StoreClosedException.class)
                .satisfies(failure -> assertThat(failure.getSuppressed())
                        .singleElement().isInstanceOf(FolderClosedException.class));

        verify(attempt, times(2)).get();
        verify(accounts, never()).markSuccess(anyLong(), any());
        verify(accounts).markFailure(eq(7L), any(Instant.class), contains("StoreClosedException"));
    }

    @Test
    void aRefusedLoginIsReportedWithoutASecondAttempt() throws Exception {
        MailReceiverFactory.Fetch attempt = mock(MailReceiverFactory.Fetch.class);
        when(attempt.get()).thenThrow(new AuthenticationFailedException("password changed"));

        assertThatThrownBy(() -> factory.poll(account, "linkedin", attempt))
                .isInstanceOf(AuthenticationFailedException.class);

        verify(attempt).get();
        verify(accounts).markFailure(eq(7L), any(Instant.class), contains("password changed"));
        verify(mailboxStates, never()).upsert(anyLong(), any(), any(), any(), any());
    }
}
