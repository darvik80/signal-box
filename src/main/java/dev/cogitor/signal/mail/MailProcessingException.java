package dev.cogitor.signal.mail;

/**
 * A single message could not be parsed or stored. Skips are limit-bounded by the batch step,
 * so a broken MIME message never fails the whole job.
 */
public class MailProcessingException extends RuntimeException {

    public MailProcessingException(String message, Throwable cause) {
        super(message, cause);
    }

    public MailProcessingException(String message) {
        super(message);
    }
}
