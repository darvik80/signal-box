package dev.cogitor.signal.domain;

import lombok.Builder;

import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * A report as it is configured on the Reports page: which messages it is about, and which columns a message of
 * that kind is asked for.
 *
 * <p>A report is a reader of the archive rather than a classifier - it never moves a message anywhere - so the
 * pipeline writes its values next to the folder assignments of the same message. The predicates are the same
 * {@link RuleCondition} language the Rules page edits, which is what lets a report be scoped to exactly the
 * folder a rule already builds. A message answers one row, or as many rows as {@link #rowPattern()} matches:
 * a digest of projects is a list, and a list belongs in rows rather than in one cell.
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
        String linkBase,
        String rowPattern,
        List<RuleCondition> conditions,
        List<ReportField> fields,
        Instant createdAt,
        Instant updatedAt) {

    /** An address a reader can follow: nothing else belongs in a link. */
    private static final Pattern ADDRESS = Pattern.compile("(?i)https?://\\S+");

    /**
     * Whether the template splits a message into rows: a digest of twenty projects is twenty answers, and the
     * columns of each of them are read inside the piece the expression matched.
     */
    public boolean splits() {
        return rowPattern != null && !rowPattern.isBlank();
    }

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

    /**
     * The value of the link column as an address a reader can follow. The text part of a campaign mail writes
     * its links as paths, so {@link #linkBase()} is what turns one into a URL; a value that already carries an
     * address is used as it stands, and anything that is neither is shown as text instead of as a link.
     */
    public String link(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String address = value.trim();
        if (!isAddress(address) && linkBase != null && !linkBase.isBlank()) {
            String base = linkBase.trim();
            while (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            address = base + (address.startsWith("/") ? address : "/" + address);
        }
        return isAddress(address) ? address : null;
    }

    /**
     * Whether a value is an address on its own, which is what {@link #link(String)} requires of a link base
     * before it is offered to a template as the host of its paths.
     */
    public static boolean isAddress(String value) {
        return value != null && ADDRESS.matcher(value.trim()).matches();
    }

    public ReportField fieldByKey(String key) {
        if (fields == null || key == null) {
            return null;
        }
        return fields.stream().filter(field -> key.equals(field.fieldKey())).findFirst().orElse(null);
    }
}
