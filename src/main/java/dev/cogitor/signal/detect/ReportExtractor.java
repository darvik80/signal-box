package dev.cogitor.signal.detect;

import dev.cogitor.signal.domain.ReportDefinition;
import dev.cogitor.signal.domain.ReportField;
import dev.cogitor.signal.repository.MessageReportRepository.Extraction;
import dev.cogitor.signal.repository.MessageReportRepository.Value;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Answers the columns of every report a message belongs to, during the same batch pass that files it.
 *
 * <p>Extraction belongs to the run rather than to the page: a report column is only sortable, filterable and
 * exportable while its value is stored, and reading the archive again on every request would tie the report
 * view to the EML files.
 *
 * <p>A column is always answered, even when nothing was found: {@code matched = false} is the difference
 * between "this template no longer fits the sender" and "the field is empty", and the report says so instead
 * of showing a blank cell. Patterns are compiled once and cached the way rule regexes are, and a pattern that
 * no longer compiles matches nothing rather than failing the message.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReportExtractor {

    /**
     * Ceiling of one stored value. A report column is a cell, not a document: a pattern written carelessly
     * against the whole body must not turn the archive into a text store.
     */
    static final int MAX_VALUE_CHARS = 2000;

    private static final Pattern NEVER = Pattern.compile("(?!)");

    private final ReportCache cache;
    private final RuleConditionEvaluator evaluator;
    private final Map<String, Pattern> patternCache = new ConcurrentHashMap<>();

    public List<Extraction> extract(long messageId, long jobExecutionId, MailContext context) {
        List<ReportDefinition> reports = cache.enabled();
        if (reports.isEmpty()) {
            return List.of();
        }
        List<String> links = reports.stream().anyMatch(ReportExtractor::asksForLinks)
                ? context.linkUrls()
                : List.of();
        List<Extraction> answers = new ArrayList<>();
        for (ReportDefinition report : reports) {
            if (!evaluator.matches(report.matchMode(), report.conditions(), context)) {
                continue;
            }
            answers.add(answer(messageId, jobExecutionId, report, context, links));
        }
        return answers;
    }

    /**
     * The columns of one template, without asking whether the message belongs to it. The editor of a report
     * uses this to look at a saved message while it is still fixing the patterns, before the predicates decide
     * whether the row is kept.
     */
    public Extraction answer(long messageId, long jobExecutionId, ReportDefinition report, MailContext context) {
        return answer(messageId, jobExecutionId, report, context,
                asksForLinks(report) ? context.linkUrls() : List.of());
    }

    /**
     * The columns of one template, in editor order, together with the verdict the report page shows as
     * incomplete: every required column has to have been found.
     */
    private Extraction answer(long messageId, long jobExecutionId, ReportDefinition report, MailContext context,
                              List<String> links) {
        List<ReportField> fields = report.fields() == null ? List.of() : report.fields();
        List<Value> values = new ArrayList<>(fields.size());
        boolean complete = true;
        for (ReportField field : fields) {
            Value value = read(field, context, links);
            values.add(value);
            if (field.required() && !value.matched()) {
                complete = false;
            }
        }
        return new Extraction(messageId, report.id(), jobExecutionId, complete, values);
    }

    private Value read(ReportField field, MailContext context, List<String> links) {
        List<String> hits = new ArrayList<>();
        Matcher matcher = compile(field).matcher("");
        for (String candidate : candidates(field, context, links)) {
            matcher.reset(candidate);
            while (matcher.find()) {
                String hit = group(matcher, field.groupNo());
                if (hit != null && !hit.isBlank()) {
                    hits.add(hit.trim());
                }
            }
        }
        if (hits.isEmpty()) {
            return new Value(field.fieldKey(), null, false);
        }
        return new Value(field.fieldKey(), truncate(pick(field, hits)), true);
    }

    /**
     * The text a column is asked of. {@link ReportField.Source#LINK} is the only multi-valued source, and the
     * only one whose candidates are prepared once per message because unfolding them costs a pass over the
     * markup.
     */
    private static List<String> candidates(ReportField field, MailContext context, List<String> links) {
        return switch (field.source()) {
            case SUBJECT -> listOf(context.subject());
            case BODY -> listOf(context.searchableText());
            case HTML -> listOf(context.htmlText());
            case LINK -> links;
            case HEADER -> listOf(context.header(field.headerName()));
            case FROM -> listOf(context.fromAddress());
            case LIST_ID -> listOf(context.listId());
        };
    }

    private static String pick(ReportField field, List<String> hits) {
        return switch (field.pick()) {
            case FIRST -> hits.getFirst();
            case LAST -> hits.getLast();
            case ALL -> String.join(field.separator() == null ? "" : field.separator(), hits);
        };
    }

    /**
     * Group {@code 0} is the whole match, which is what lets a column capture nothing and still read the
     * address it matched. A group the pattern does not have is no answer, not a crash.
     */
    private static String group(Matcher matcher, int groupNo) {
        return groupNo == 0 ? matcher.group()
                : groupNo <= matcher.groupCount() ? matcher.group(groupNo) : null;
    }

    private Pattern compile(ReportField field) {
        String expression = field.pattern() == null ? "" : field.pattern();
        return patternCache.computeIfAbsent(expression, ignored -> {
            try {
                return Pattern.compile(expression);
            } catch (PatternSyntaxException e) {
                log.warn("Invalid report pattern in column '{}': {}", field.fieldKey(), expression);
                return NEVER;
            }
        });
    }

    private static boolean asksForLinks(ReportDefinition report) {
        return report.fields() != null
                && report.fields().stream().anyMatch(field -> field.source() == ReportField.Source.LINK);
    }

    private static String truncate(String value) {
        return value.length() <= MAX_VALUE_CHARS ? value : value.substring(0, MAX_VALUE_CHARS);
    }

    private static List<String> listOf(String value) {
        return value == null ? List.of() : List.of(value);
    }
}
