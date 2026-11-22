package dev.cogitor.signal.mail;

import jakarta.mail.FolderClosedException;
import jakarta.mail.MessagingException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The text an operator reads as the last error of an account. Mail failures arrive as a chain and the sentence
 * that explains them is rarely in the frame that is thrown: {@code FolderClosedException} carries no text at all,
 * while the answer of the server sits one cause further out. Collapsing the chain to one class name - what this
 * code used to do - turned every such failure into the same unreadable word.
 */
class MailReceiverFactoryTest {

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
}
