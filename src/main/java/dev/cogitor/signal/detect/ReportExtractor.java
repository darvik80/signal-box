package dev.cogitor.signal.detect;

import dev.cogitor.signal.domain.ReportDefinition;
import dev.cogitor.signal.domain.ReportField;
import dev.cogitor.signal.repository.MessageReportRepository.Extraction;
import dev.cogitor.signal.repository.MessageReportRepository.Value;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * <p>A template that carries a row pattern reads the message as a list: every match of the pattern becomes a
 * row of its own, and the text that match covered is the region its columns are answered from. Filtering
 * belongs in the same expression — a pattern that matches only the projects worth answering drops the rest
 * without leaving a half-filled row behind. What a message holds once, its subject and its sender, is read
 * from the message; everything else of such a report is read from the row.
 *
 * <p>Which messages a template is asked of is the business of its predicates, and {@code FOLDER} answers that
 * from the folder the run just filed the message into. A template scoped that way spends its expression on the
 * messages that already belong to it, which is the difference between reading a digest and reading the archive.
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

    /**
     * Ceiling of the rows one message may answer. An expression written without a bound - a digit, a space -
     * would otherwise turn a single mail into a thousand stored rows.
     */
    static final int MAX_ROWS_PER_MESSAGE = 64;

    private static final Pattern NEVER = Pattern.compile("(?!)");

    private final ReportCache cache;
    private final RuleConditionEvaluator evaluator;
    private final Map<String, Pattern> patternCache = new ConcurrentHashMap<>();

    public List<Extraction> extract(long messageId, long jobExecutionId, MailContext context,
                                    List<String> folderCodes) {
        List<ReportDefinition> reports = cache.enabled();
        if (reports.isEmpty()) {
            return List.of();
        }
        // a report that splits harvests the links of every piece itself, so the whole message is only walked
        // for the templates that answer it as one row
        List<String> links = reports.stream().anyMatch(report -> !report.splits() && asksForLinks(report))
                ? context.linkUrls()
                : List.of();
        List<Extraction> answers = new ArrayList<>();
        for (ReportDefinition report : reports) {
            if (!evaluator.matches(report.matchMode(), report.conditions(), context, folderCodes)) {
                continue;
            }
            keepRows(answers, messageId, jobExecutionId, report, context, links);
        }
        return answers;
    }

    /**
     * The rows one template takes from a message, without asking whether the message belongs to it. The editor
     * of a report uses this to look at a saved message while it is still fixing the patterns, before the
     * predicates decide which rows are kept.
     */
    public List<Extraction> answer(long messageId, long jobExecutionId, ReportDefinition report,
                                  MailContext context) {
        List<Extraction> rows = new ArrayList<>();
        keepRows(rows, messageId, jobExecutionId, report, context,
                 asksForLinks(report) ? context.linkUrls() : List.of());
        return rows;
    }

    /**
     * The rows one template keeps for a message, appended to {@code kept} and numbered along with what is
     * already in it. A mailer that sends several lists repeats one posting across them, and the second copy
     * answers with exactly the columns of the first: a job a reader has seen twice is not two jobs, so a row
     * whose values all repeat an earlier row of the same template in the same message is dropped.
     */
    private void keepRows(List<Extraction> kept, long messageId, long jobExecutionId, ReportDefinition report,
                          MailContext context, List<String> links) {
        Set<List<Value>> seen = new HashSet<>();
        for (Region region : regions(report, context, links)) {
            Extraction row = answer(messageId, jobExecutionId, report, context, region, kept.size());
            if (seen.add(row.values())) {
                kept.add(row);
            }
        }
    }

    /**
     * The pieces of a message a report answers. One template that does not split reads the whole of it, and
     * only harvests its links once for the message; a splitting one cuts a region per match of its expression
     * and asks for the addresses written inside each of them.
     */
    private List<Region> regions(ReportDefinition report, MailContext context, List<String> links) {
        if (!report.splits()) {
            return List.of(new Region(null, links));
        }
        List<Region> regions = new ArrayList<>();
        Matcher matcher = compile(report.rowPattern(), "rowPattern").matcher(context.searchableText());
        boolean wantsLinks = asksForLinks(report);
        while (regions.size() < MAX_ROWS_PER_MESSAGE && matcher.find()) {
            String text = matcher.group();
            regions.add(new Region(text, wantsLinks ? MailContext.linksIn(text) : List.of()));
        }
        return regions;
    }

    /**
     * The columns of one row, in editor order, together with the verdict the report page shows as incomplete:
     * every required column has to have been found.
     */
    private Extraction answer(long messageId, long jobExecutionId, ReportDefinition report, MailContext context,
                              Region region, int rowNo) {
        List<ReportField> fields = report.fields() == null ? List.of() : report.fields();
        List<Value> values = new ArrayList<>(fields.size());
        boolean complete = true;
        for (ReportField field : fields) {
            Value value = read(field, context, region);
            values.add(value);
            if (field.required() && !value.matched()) {
                complete = false;
            }
        }
        return new Extraction(messageId, report.id(), jobExecutionId, rowNo, complete, values);
    }

    private Value read(ReportField field, MailContext context, Region region) {
        List<String> hits = new ArrayList<>();
        Matcher matcher = compile(field.pattern(), field.fieldKey()).matcher("");
        for (String candidate : candidates(field, context, region)) {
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
     * The text a column is asked of. A row of a split report is read from the piece of the message it was
     * carved out of, so the body, the markup and the links of a row are that piece and nothing around it; a
     * column of a message that is read whole asks the part of the message its source names.
     */
    private static List<String> candidates(ReportField field, MailContext context, Region region) {
        return switch (field.source()) {
            case SUBJECT -> listOf(context.subject());
            case BODY -> listOf(region.text() == null ? context.searchableText() : region.text());
            case HTML -> listOf(region.text() == null ? context.htmlText() : region.text());
            case LINK -> region.links();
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
        return compile(field.pattern(), "column " + field.fieldKey());
    }

    /**
     * An expression that is not a valid regular expression is cached as an expression that never matches: a
     * template broken by a hand stays in the database, answers nothing, and says so through its columns.
     */
    private Pattern compile(String expression, String where) {
        String text = expression == null ? "" : expression;
        return patternCache.computeIfAbsent(text, ignored -> {
            try {
                return Pattern.compile(text);
            } catch (PatternSyntaxException e) {
                log.warn("Invalid report pattern in {}: {}", where, text);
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

    /**
     * The piece of a message one row of a report is read from. A null text is the message itself, which is what
     * a template without a row pattern answers at row {@code 0}, and the links of a region are the addresses
     * written inside it rather than the whole of what the message carries.
     */
    private record Region(String text, List<String> links) {
    }
}
