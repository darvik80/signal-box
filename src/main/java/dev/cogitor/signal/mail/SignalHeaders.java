package dev.cogitor.signal.mail;

/**
 * Custom message headers used to carry the source context through Spring Integration channels.
 */
public final class SignalHeaders {

    public static final String ACCOUNT_ID = "signalAccountId";
    public static final String MAILBOX = "signalMailbox";

    private SignalHeaders() {
    }
}
