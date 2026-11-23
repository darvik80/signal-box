package dev.cogitor.signal.domain;

import lombok.Builder;

import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

/**
 * A rule configured from the UI. Rules behave like a detector: every matching rule adds its
 * target folder to the message.
 *
 * @param reviewStatus the triage a match sets, or {@code null} to leave the review status of the message alone
 */
@Builder(toBuilder = true)
public record MailRule(
        Long id,
        String name,
        boolean enabled,
        int priority,
        MatchMode matchMode,
        long targetFolderId,
        boolean stopOnMatch,
        MailMessage.ReviewStatus reviewStatus,
        List<RuleCondition> conditions,
        Instant createdAt,
        Instant updatedAt) {

    public enum MatchMode {ALL, ANY}

    /**
     * The predicates as one line, in editor order: {@code SUBJECT CONTAINS invoice AND NOT LIST_ID CONTAINS
     * news.example.org}. Written verbatim into {@link RuleRevision}, so it is a snapshot format rather than
     * a label and must stay parseable by a human reading the history.
     */
    public String definition() {
        if (conditions == null || conditions.isEmpty()) {
            return "";
        }
        return conditions.stream().map(RuleCondition::describe)
                .collect(Collectors.joining(matchMode == MatchMode.ALL ? " AND " : " OR "));
    }
}
