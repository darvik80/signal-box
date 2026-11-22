package dev.cogitor.signal.mail;

/**
 * Channel names shared between the integration configuration and message handlers.
 */
public final class MailChannels {

    /**
     * Ingest channel; backed by a single threaded executor so SQLite writes never interleave.
     */
    public static final String INGEST = "mailIngestChannel";

    private MailChannels() {
    }
}
