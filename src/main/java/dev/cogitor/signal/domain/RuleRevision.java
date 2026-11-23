package dev.cogitor.signal.domain;

import java.time.Instant;

/**
 * One saved state of a {@link MailRule}.
 *
 * <p>Folder assignments record the rule name and reason, so without this snapshot a rule edit would silently
 * rewrite history: the assignment of last month could no longer be explained. The row is written on every
 * change and never updated, and {@code ruleId} keeps pointing at a rule that may already be deleted.
 *
 * @param definition the predicates as they were at that moment, rendered once by {@link MailRule#definition()}
 * @param reviewStatus the triage the rule set then, {@code null} when it set none
 */
public record RuleRevision(
        Long id,
        long ruleId,
        Action action,
        String name,
        MailRule.MatchMode matchMode,
        int priority,
        Long targetFolderId,
        boolean enabled,
        boolean stopOnMatch,
        MailMessage.ReviewStatus reviewStatus,
        String definition,
        Instant createdAt) {

    /**
     * What happened to the rule; the value is also the check constraint of the column.
     */
    public enum Action {CREATED, UPDATED, ENABLED, DISABLED, DELETED}
}
