package dev.cogitor.signal.domain;

import java.time.Instant;

/**
 * Incremental fetch marker per account and mailbox.
 */
public record MailboxState(
        long accountId,
        String mailbox,
        Long uidValidity,
        Long lastUid,
        Instant lastPollAt
) {
}
