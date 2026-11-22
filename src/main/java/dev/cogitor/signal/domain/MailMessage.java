package dev.cogitor.signal.domain;

import java.time.Instant;

/**
 * Metadata of an ingested message. The body itself lives on disk as an {@code .eml} file
 * referenced by {@link #emlPath()}.
 */
public record MailMessage(
        long id,
        long accountId,
        String mailbox,
        Long uidValidity,
        Long imapUid,
        String rfcMessageId,
        String dedupeKey,
        String subject,
        String fromAddr,
        String fromName,
        String toAddrs,
        String ccAddrs,
        Instant sentAt,
        Instant receivedAt,
        long sizeBytes,
        int attachmentCount,
        String emlPath,
        State state,
        ReviewStatus reviewStatus,
        String matchedSummary,
        Long jobExecutionId,
        String error,
        Instant createdAt,
        Instant processedAt,
        Instant updatedAt) {

    /**
     * Processing lifecycle: ingested, classified by the batch job, or failed to classify.
     */
    public enum State {RECEIVED, PROCESSED, FAILED}

    /**
     * Manual triage lifecycle, driven from the UI.
     */
    public enum ReviewStatus {NEW, IN_REVIEW, DONE, ARCHIVED}
}
