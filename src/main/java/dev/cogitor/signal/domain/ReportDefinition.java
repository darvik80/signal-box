package dev.cogitor.signal.domain;

import lombok.Builder;

import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

/**
 * A report as it is configured on the Reports page: which messages it is about, and which columns a message of
 * that kind is asked for.
 *
 * <p>A report is a reader of the archive rather than a classifier - it never moves a message anywhere - so the
 * pipeline writes its values next to the folder assignments of the same message. The predicates are the same
 * {@link RuleCondition} language the Rules page edits, which is what lets a report be scoped to exactly the
 * folder a rule already builds.
 */
@Builder(toBuilder = true)
public record ReportDefinition(
        Long id,
        String code,
        String name,
        boolean enabled,
        int priority,
        MailRule.MatchMode matchMode,
        String linkField,
        List<RuleCondition> conditions,
        List<ReportField> fields,
        Instant createdAt,
        Instant updatedAt) {

    /**
     * The predicates as one line, in editor order, in the same shape the rule history renders: a report template
     * is quoted back to the operator when it is tested against a message.
     */
    public String definition() {
        if (conditions == null || conditions.isEmpty()) {
            return "";
        }
        return conditions.stream().map(RuleCondition::describe)
                .collect(Collectors.joining(matchMode == MailRule.MatchMode.ALL ? " AND " : " OR "));
    }

    /** The columns a row is incomplete without. */
    public List<ReportField> requiredFields() {
        if (fields == null) {
            return List.of();
        }
        return fields.stream().filter(ReportField::required).toList();
    }

    public ReportField fieldByKey(String key) {
        if (fields == null || key == null) {
            return null;
        }
        return fields.stream().filter(field -> key.equals(field.fieldKey())).findFirst().orElse(null);
    }
}
