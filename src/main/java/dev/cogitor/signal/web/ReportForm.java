package dev.cogitor.signal.web;

import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.ReportDefinition;
import dev.cogitor.signal.domain.ReportField;
import dev.cogitor.signal.domain.RuleCondition;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * Bound from {@code reports/form.html}; {@link #conditions} and {@link #fields} map one-to-one onto the
 * dynamic rows of the editor.
 *
 * <p>A predicate row is the row of the rule editor, reused rather than copied: a report scopes itself to
 * messages with the same language, so the two editors must not be able to drift apart.
 */
@Getter
@Setter
public class ReportForm {

    private Long id;
    private String code;
    private String name;
    private boolean enabled = true;
    private Integer priority = 100;
    private MailRule.MatchMode matchMode = MailRule.MatchMode.ALL;
    private String linkField;
    private String linkBase;
    private String rowPattern;
    private List<RuleForm.ConditionRow> conditions = new ArrayList<>(List.of(new RuleForm.ConditionRow()));
    private List<ColumnRow> fields = new ArrayList<>(List.of(new ColumnRow()));

    public static ReportForm empty() {
        return new ReportForm();
    }

    public static ReportForm of(ReportDefinition report) {
        ReportForm form = new ReportForm();
        form.id = report.id();
        form.code = report.code();
        form.name = report.name();
        form.enabled = report.enabled();
        form.priority = report.priority();
        form.matchMode = report.matchMode();
        form.linkField = report.linkField();
        form.linkBase = report.linkBase();
        form.rowPattern = report.rowPattern();
        form.conditions = new ArrayList<>();
        for (RuleCondition condition : report.conditions()) {
            RuleForm.ConditionRow row = new RuleForm.ConditionRow();
            row.setField(condition.field().name());
            row.setOperator(condition.operator().name());
            row.setValue(condition.value());
            row.setCaseSensitive(condition.caseSensitive());
            row.setNegate(condition.negate());
            form.conditions.add(row);
        }
        if (form.conditions.isEmpty()) {
            form.conditions.add(new RuleForm.ConditionRow());
        }
        form.fields = new ArrayList<>();
        for (ReportField field : report.fields()) {
            ColumnRow row = new ColumnRow();
            row.setFieldKey(field.fieldKey());
            row.setLabel(field.label());
            row.setSource(field.source().name());
            row.setHeaderName(field.headerName());
            row.setPattern(field.pattern());
            row.setGroupNo(field.groupNo());
            row.setPick(field.pick().name());
            row.setSeparator(field.separator());
            row.setRequired(field.required());
            form.fields.add(row);
        }
        if (form.fields.isEmpty()) {
            form.fields.add(new ColumnRow());
        }
        return form;
    }

    /**
     * One editable column of the report: a name a reader sees and the pattern that produces its value.
     */
    @Getter
    @Setter
    public static class ColumnRow {

        private String fieldKey;
        private String label;
        private String source = ReportField.Source.SUBJECT.name();
        private String headerName;
        private String pattern;
        private Integer groupNo = 1;
        private String pick = ReportField.Pick.FIRST.name();
        private String separator = ", ";
        private boolean required;
    }
}
