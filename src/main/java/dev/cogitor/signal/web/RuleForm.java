package dev.cogitor.signal.web;

import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.RuleCondition;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * Bound from {@code rules/form.html}; {@link #conditions} maps one-to-one onto the dynamic
 * condition rows of the editor.
 */
@Getter
@Setter
public class RuleForm {

    private Long id;
    private String name;
    private boolean enabled = true;
    private Integer priority = 100;
    private MailRule.MatchMode matchMode = MailRule.MatchMode.ALL;
    private Long targetFolderId;
    private boolean stopOnMatch;
    /** The triage a match sets; stays {@code null} when the editor leaves the empty option chosen. */
    private MailMessage.ReviewStatus reviewStatus;
    private List<ConditionRow> conditions = new ArrayList<>(List.of(new ConditionRow()));

    public static RuleForm empty() {
        return new RuleForm();
    }

    public static RuleForm of(MailRule rule) {
        RuleForm form = new RuleForm();
        form.id = rule.id();
        form.name = rule.name();
        form.enabled = rule.enabled();
        form.priority = rule.priority();
        form.matchMode = rule.matchMode();
        form.targetFolderId = rule.targetFolderId();
        form.stopOnMatch = rule.stopOnMatch();
        form.reviewStatus = rule.reviewStatus();
        form.conditions = new ArrayList<>();
        for (RuleCondition condition : rule.conditions()) {
            ConditionRow row = new ConditionRow();
            row.field = condition.field().name();
            row.operator = condition.operator().name();
            row.value = condition.value();
            row.caseSensitive = condition.caseSensitive();
            row.negate = condition.negate();
            form.conditions.add(row);
        }
        if (form.conditions.isEmpty()) {
            form.conditions.add(new ConditionRow());
        }
        return form;
    }

    /**
     * One editable predicate row.
     */
    @Getter
    @Setter
    public static class ConditionRow {

        private String field = RuleCondition.Field.SUBJECT.name();
        private String operator = RuleCondition.Operator.CONTAINS.name();
        private String value;
        private boolean caseSensitive;
        private boolean negate;
    }
}
