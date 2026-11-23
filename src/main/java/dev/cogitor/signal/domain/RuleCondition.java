package dev.cogitor.signal.domain;

/**
 * A single predicate of a {@link MailRule}. {@code ANY_HEADER} stores {@code "Header-Name: pattern"}
 * in {@link #value()} because a header name is required in addition to the operand.
 *
 * <p>{@code negate} inverts the predicate, which is how "from freelancer.com but not a newsletter" is
 * expressed. Note that an inverted predicate on an absent field is a match: {@code NOT LIST_ID} matches
 * every message without that header.
 *
 * <p>{@code FOLDER} is the one predicate that does not read the message: it reads the codes of the virtual
 * folders it was filed into. Only a report template can ask it, because the run that files the message knows
 * its folders while the pipeline that files it does not - a rule would be asking about the assignment it has
 * not made yet. {@code RuleService} rejects it there, and {@code ReportService} checks its operand against the
 * folder table.
 */
public record RuleCondition(
        Long id,
        long ruleId,
        Field field,
        Operator operator,
        String value,
        boolean caseSensitive,
        boolean negate,
        int position) {

    public enum Field {
        FROM, FROM_DOMAIN, TO, CC, SUBJECT, ANY_HEADER, LIST_ID,
        SIZE, ATTACHMENT_COUNT, ATTACHMENT_NAME, ATTACHMENT_TYPE,
        BODY_TEXT, BODY_HTML, HAS_HTML, FOLDER
    }

    public enum Operator {
        EQUALS, CONTAINS, STARTS_WITH, ENDS_WITH, REGEX, IN_LIST, GT, LT
    }

    public boolean numericOperand() {
        return field == Field.SIZE || field == Field.ATTACHMENT_COUNT;
    }

    public boolean numericOperator() {
        return operator == Operator.GT || operator == Operator.LT;
    }

    /**
     * Technical one-line rendering of the predicate, used by the rule history. Field and operator are enum
     * names, so the text stays stable while the wording of the UI changes.
     */
    public String describe() {
        StringBuilder line = new StringBuilder();
        if (negate) {
            line.append("NOT ");
        }
        line.append(field).append(' ').append(operator);
        if (value != null && !value.isBlank()) {
            line.append(' ').append(value.trim());
        }
        return line.toString();
    }
}
