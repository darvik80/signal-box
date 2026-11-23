package dev.cogitor.signal.detect;

import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.RuleCondition;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Evaluates the condition matrix of a rule against a message.
 *
 * <p>Regex operands are compiled once and cached. Input is bounded ({@code max-body-chars} and the
 * header set is small), but a pathological pattern can still be slow — rules are user-authored, so
 * keep {@code REGEX} for well-understood patterns.
 *
 * <p>{@code FOLDER} is answered from the folder codes a caller hands over rather than from the message, so
 * every entry point comes in two shapes: with the folders the caller knows and without them. A caller that
 * knows none - a rule, a detector - gets an empty list, which {@code FOLDER} never matches positively.
 */
@Slf4j
@Component
public class RuleConditionEvaluator {

    private final Map<String, Pattern> regexCache = new ConcurrentHashMap<>();

    public boolean matches(MailRule rule, MailContext context) {
        return matches(rule.matchMode(), rule.conditions(), context, List.of());
    }

    /**
     * The same decision for any set of predicates, which is what lets a report scope itself with the language
     * of the Rules page instead of inventing a second condition dialect. An empty set matches nothing: a report
     * without predicates would claim the whole archive.
     */
    public boolean matches(MailRule.MatchMode matchMode, List<RuleCondition> conditions, MailContext context) {
        return matches(matchMode, conditions, context, List.of());
    }

    /**
     * @param folders the codes of the virtual folders the message was filed into, for the {@code FOLDER}
     *                predicate; empty where the folders are not known yet
     */
    public boolean matches(MailRule.MatchMode matchMode, List<RuleCondition> conditions, MailContext context,
                           List<String> folders) {
        if (conditions == null || conditions.isEmpty()) {
            return false;
        }
        boolean all = matchMode == MailRule.MatchMode.ALL;
        for (RuleCondition condition : conditions) {
            if (!matches(condition, context, folders)) {
                if (all) {
                    return false;
                }
            } else if (!all) {
                return true;
            }
        }
        return all;
    }

    public boolean matches(RuleCondition condition, MailContext context) {
        return matches(condition, context, List.of());
    }

    public boolean matches(RuleCondition condition, MailContext context, List<String> folders) {
        return condition.negate() != positive(condition, context, folders);
    }

    /**
     * The predicate without its inversion. An absent field is never a positive match, so a negated
     * condition turns "no such header" into a match - that is the documented intent.
     */
    private boolean positive(RuleCondition condition, MailContext context, List<String> folders) {
        String operand = condition.value() == null ? "" : condition.value();
        switch (condition.field()) {
            case SIZE -> {
                return compareNumber(context.sizeBytes(), operand, condition.operator());
            }
            case ATTACHMENT_COUNT -> {
                return compareNumber(context.attachments().size(), operand, condition.operator());
            }
            case HAS_HTML -> {
                boolean expected = Boolean.parseBoolean(operand.trim());
                boolean actual = context.hasHtml();
                return condition.operator() == RuleCondition.Operator.EQUALS ? actual == expected : actual != expected;
            }
            case ANY_HEADER -> {
                return matchAnyHeader(operand, condition, context);
            }
            case FOLDER -> {
                return anyMatch(folders, operand, condition);
            }
            default -> {
                // fall through to the value list below
            }
        }
        return anyMatch(valuesOf(condition.field(), context), operand, condition);
    }

    private List<String> valuesOf(RuleCondition.Field field, MailContext context) {
        return switch (field) {
            case FROM -> listOf(context.fromAddress());
            case FROM_DOMAIN -> listOf(context.fromDomain());
            case TO -> context.to();
            case CC -> context.cc();
            case SUBJECT -> listOf(context.subject());
            case LIST_ID -> listOf(context.listId());
            case ATTACHMENT_NAME -> context.attachmentNames();
            case ATTACHMENT_TYPE -> context.attachmentTypes();
            case BODY_TEXT -> listOf(context.searchableText());
            case BODY_HTML -> listOf(context.htmlText());
            case SIZE, ATTACHMENT_COUNT, HAS_HTML, ANY_HEADER, FOLDER -> List.of();
        };
    }

    private boolean matchAnyHeader(String operand, RuleCondition condition, MailContext context) {
        int colon = operand.indexOf(':');
        if (colon < 0) {
            log.debug("ANY_HEADER condition without 'Header-Name:' prefix ignored");
            return false;
        }
        String headerName = operand.substring(0, colon).trim();
        String value = operand.substring(colon + 1).trim();
        return anyMatch(context.headerValues(headerName), value, condition);
    }

    private boolean anyMatch(List<String> values, String operand, RuleCondition condition) {
        if (values == null || values.isEmpty()) {
            return false;
        }
        for (String value : values) {
            if (value != null && matchOne(value, operand, condition)) {
                return true;
            }
        }
        return false;
    }

    private boolean matchOne(String actual, String operand, RuleCondition condition) {
        String left = condition.caseSensitive() ? actual : actual.toLowerCase(Locale.ROOT);
        String right = condition.caseSensitive() ? operand : operand.toLowerCase(Locale.ROOT);
        return switch (condition.operator()) {
            case EQUALS -> left.equals(right);
            case CONTAINS -> left.contains(right);
            case STARTS_WITH -> left.startsWith(right);
            case ENDS_WITH -> left.endsWith(right);
            case IN_LIST -> inList(left, operand, condition.caseSensitive());
            case REGEX -> regex(operand, condition.caseSensitive()).matcher(actual).find();
            case GT, LT -> false; // numeric operands are handled by compareNumber
        };
    }

    private static boolean inList(String actual, String operand, boolean caseSensitive) {
        for (String candidate : operand.split("[,\\n;]")) {
            String trimmed = candidate.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (caseSensitive ? trimmed.equals(actual) : trimmed.equalsIgnoreCase(actual)) {
                return true;
            }
        }
        return false;
    }

    private Pattern regex(String expression, boolean caseSensitive) {
        String key = (caseSensitive ? "s:" : "i:") + expression;
        return regexCache.computeIfAbsent(key, ignored -> {
            try {
                return Pattern.compile(expression,
                        caseSensitive ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            } catch (PatternSyntaxException e) {
                log.warn("Invalid regex in rule condition: {}", expression);
                return Pattern.compile("$^");
            }
        });
    }

    private static boolean compareNumber(long actual, String operand, RuleCondition.Operator operator) {
        long expected;
        try {
            expected = Long.parseLong(operand.trim());
        } catch (NumberFormatException e) {
            return false;
        }
        return switch (operator) {
            case GT -> actual > expected;
            case LT -> actual < expected;
            case EQUALS -> actual == expected;
            default -> false;
        };
    }

    private static List<String> listOf(String value) {
        if (value == null) {
            return List.of();
        }
        List<String> values = new ArrayList<>(1);
        values.add(value);
        return values;
    }
}
