package dev.cogitor.signal.repository;

import dev.cogitor.signal.domain.MailMessage;
import lombok.Builder;

import java.time.Instant;

/**
 * Search criteria for the message browser. All fields are optional and combined with AND.
 */
@Builder
public record MessageFilter(
        Long accountId,
        Long folderId,
        MailMessage.State state,
        MailMessage.ReviewStatus reviewStatus,
        String sender,
        String subject,
        Instant since,
        Instant until) {

    public static MessageFilter none() {
        return builder().build();
    }
}
