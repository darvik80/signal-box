package dev.cogitor.signal.web;

import dev.cogitor.signal.detect.MailContext;
import dev.cogitor.signal.detect.MailContextFactory;
import dev.cogitor.signal.detect.ReportCache;
import dev.cogitor.signal.detect.ReportExtractor;
import dev.cogitor.signal.detect.RuleConditionEvaluator;
import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.ReportDefinition;
import dev.cogitor.signal.domain.ReportField;
import dev.cogitor.signal.domain.RuleCondition;
import dev.cogitor.signal.domain.VirtualFolder;
import dev.cogitor.signal.i18n.MessageRef;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.mail.EmlStore;
import dev.cogitor.signal.repository.FolderRepository;
import dev.cogitor.signal.repository.MessageFilter;
import dev.cogitor.signal.repository.MessageFolderRepository;
import dev.cogitor.signal.repository.MessageReportRepository.Extraction;
import dev.cogitor.signal.repository.MessageReportRepository;
import dev.cogitor.signal.repository.MessageRepository;
import dev.cogitor.signal.repository.ReportRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Report templates: CRUD, the checks an editor needs, the "test this template against a message" feature and
 * the re-extract that applies an edited template to the messages already in the archive.
 *
 * <p>Every write invalidates {@link ReportCache} so the next batch chunk sees the change. Values are not
 * recomputed by a save - that would re-read the whole archive on every keystroke - they are recomputed by
 * {@link #reExtract(long, int)}, which reuses the reprocess mechanism of the message browser.
 */
@Service
@RequiredArgsConstructor
public class ReportService {

    /** A column key names a stored row, so it is written once as a slug and then only renamed by its label. */
    private static final Pattern FIELD_KEY = Pattern.compile("[a-z][a-z0-9_-]{0,39}");

    /**
     * How many candidate queries one re-extract may spread over. A long IN_LIST would otherwise turn one click
     * into a hundred scans; past this bound the condition is dropped instead, which widens the snapshot.
     */
    private static final int MAX_SCOPES = 8;

    private final ReportRepository reports;
    private final MessageReportRepository answers;
    private final MessageFolderRepository messageFolders;
    private final FolderRepository folderRepository;
    private final ReportCache cache;
    private final ReportExtractor extractor;
    private final RuleConditionEvaluator evaluator;
    private final MessageRepository messages;
    private final MessageQueryService query;
    private final EmlStore emlStore;
    private final MailContextFactory contextFactory;
    private final UiText text;

    public List<ReportDefinition> findAll() {
        return reports.findAll();
    }

    public ReportDefinition require(long id) {
        return reports.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        text.of("error.report.notFound", id)));
    }

    public ReportDefinition requireCode(String code) {
        return reports.findByCode(code)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        text.of("error.report.codeNotFound", code)));
    }

    public ReportForm formFor(long id) {
        return ReportForm.of(require(id));
    }

    public Map<String, MessageRef> validate(ReportForm form) {
        Map<String, MessageRef> errors = new LinkedHashMap<>();
        String code = form.getCode() == null ? "" : form.getCode().trim().toLowerCase(Locale.ROOT);
        if (code.isEmpty()) {
            errors.put("code", MessageRef.of("field.report.codeRequired"));
        } else if (!FIELD_KEY.matcher(code).matches()) {
            errors.put("code", MessageRef.of("field.report.codeSlug"));
        } else if (reports.codeTaken(code, form.getId())) {
            errors.put("code", MessageRef.of("field.report.codeTaken", code));
        }
        if (blank(form.getName())) {
            errors.put("name", MessageRef.of("field.report.nameRequired"));
        }
        if (form.getPriority() != null && form.getPriority() < 0) {
            errors.put("priority", MessageRef.of("field.report.priorityNegative"));
        }
        errors.putAll(validateConditions(form));
        errors.putAll(validateColumns(form));
        validateLink(form, errors);
        validateRows(form, errors);
        return errors;
    }

    public long create(ReportForm form) {
        Instant now = Instant.now();
        ReportDefinition report = build(form, now, now);
        long id = reports.insert(report);
        cache.invalidate();
        return id;
    }

    public void update(long id, ReportForm form) {
        ReportDefinition existing = require(id);
        reports.update(build(form, existing.createdAt(), Instant.now()));
        cache.invalidate();
    }

    public void delete(long id) {
        reports.delete(id);
        cache.invalidate();
    }

    public boolean toggle(long id) {
        ReportDefinition existing = require(id);
        reports.update(existing.toBuilder().enabled(!existing.enabled()).build());
        cache.invalidate();
        return !existing.enabled();
    }

    /**
     * Replays the template against the stored EML of one message and reports every column of every row it
     * takes from it, whether or not the message belongs to the report: an operator who fixes a pattern wants to
     * see what the pattern found, not only that the predicates were satisfied. A template that splits the
     * message answers as many rows as its expression matched, and one that matched nothing answers none, which
     * is the difference between an outdated template and a message that simply does not carry the list.
     *
     * <p>A {@code FOLDER} predicate is answered from the assignments the message holds now, so what the editor
     * sees is what the job would have decided about this message today.
     */
    public ReportTestResult test(long reportId, long messageId) {
        ReportDefinition report = require(reportId);
        MailMessage message = messages.findById(messageId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        text.of("error.message.notFound", messageId)));
        if (!emlStore.exists(message.emlPath())) {
            return new ReportTestResult(false, text.of("error.eml.missingForMessage"), report.definition(),
                    List.of());
        }
        MailContext context;
        try {
            context = contextFactory.create(emlStore.read(message.emlPath()), message.receivedAt());
        } catch (RuntimeException e) {
            return new ReportTestResult(false, text.of("error.report.parseFailed", e.getMessage()),
                    report.definition(), List.of());
        }
        boolean matched = evaluator.matches(report.matchMode(), report.conditions(), context,
                folderCodesOf(messageId));
        List<ReportField> fields = report.fields();
        List<TestRow> rows = new ArrayList<>();
        for (Extraction answer : extractor.answer(messageId, 0L, report, context)) {
            List<ColumnResult> columns = new ArrayList<>();
            for (int i = 0; i < fields.size(); i++) {
                ReportField field = fields.get(i);
                var value = answer.values().get(i);
                columns.add(new ColumnResult(field.fieldKey(), field.label(), field.source().name(),
                        value.value(), value.matched(), field.required()));
            }
            rows.add(new TestRow(answer.rowNo(), List.copyOf(columns)));
        }
        String summary = text.of(matched ? "flash.report.testMatched" : "flash.report.testNotMatched", messageId);
        return new ReportTestResult(matched, summary, report.definition(), List.copyOf(rows));
    }

    /**
     * Replays the template over the messages it can answer: the rows it already holds plus the newest messages
     * its conditions could still claim. The second half is what makes a template written after the archive had
     * filled up useful - without it, the mail it was designed for would have been processed long ago and would
     * never be asked again. A condition that names a folder limits the candidates to the members of that
     * folder, which is what a template scoped to a rule's output should walk: the pile the rule made, not the
     * archive. Capped like every other bulk action.
     */
    public MessageQueryService.BulkReprocess reExtract(long reportId, int limit) {
        ReportDefinition report = require(reportId);
        int cap = Math.min(Math.max(limit, 1), MessageQueryService.MAX_BULK_REPROCESS);
        Set<Long> ids = new LinkedHashSet<>(answers.selectMessageIds(reportId, cap));
        List<MessageFilter> scopes = scopes(report);
        for (MessageFilter scope : scopes) {
            ids.addAll(messages.findIdsMatching(scope, cap));
        }
        if (ids.isEmpty()) {
            return new MessageQueryService.BulkReprocess(0, 0, null);
        }
        long candidates = ids.size();
        for (MessageFilter scope : scopes) {
            candidates = Math.max(candidates, messages.count(scope));
        }
        return new MessageQueryService.BulkReprocess(ids.size(), candidates, query.reprocess(ids));
    }

    /**
     * The messages the conditions of a template can be narrowed to with the columns the message table has: the
     * browser's {@code sender} and {@code subject} patterns are {@code LIKE '%…%'} searches, so they cover
     * EQUALS, CONTAINS, STARTS_WITH and ENDS_WITH at once, and one branch per value covers IN_LIST. A
     * {@code FOLDER} predicate is tighter than either, because the folder table already lists the messages the
     * rules picked out for the report to read.
     *
     * <p>Everything is dropped rather than guessed at when it cannot be expressed - a header, a number, a
     * regex, an inverted predicate - because dropping only widens the snapshot and the batch job still decides
     * message by message with the real {@link RuleConditionEvaluator}. A template made of nothing but
     * inexpressible conditions is therefore replayed over the newest messages of the whole archive, which is
     * less precise than a scan of its own but is the opposite of re-extracting nothing.
     */
    private List<MessageFilter> scopes(ReportDefinition report) {
        List<RuleCondition> conditions = report.conditions() == null ? List.of() : report.conditions();
        boolean all = report.matchMode() == MailRule.MatchMode.ALL;
        // an AND of conditions starts from the unscoped branch and tightens it; an OR collects one branch each
        List<MessageFilter> branches = all ? new ArrayList<>(List.of(MessageFilter.none())) : new ArrayList<>();
        for (RuleCondition condition : conditions) {
            List<MessageFilter> narrowed = branches(all ? branches : List.of(MessageFilter.none()), condition);
            if (narrowed == null) {
                // an ANY report cannot be scoped condition by condition if one of them escapes the table
                if (!all) {
                    return List.of(MessageFilter.none());
                }
                continue;
            }
            if (all) {
                branches = narrowed;
            } else {
                branches.addAll(narrowed);
            }
        }
        return branches.isEmpty() ? List.of(MessageFilter.none()) : branches;
    }

    /**
     * One predicate folded into the candidate branches, or {@code null} when the message table cannot express
     * it. An inverted predicate is skipped instead: it excludes messages, and an exclusion the snapshot cannot
     * apply simply leaves the set wider than the template will answer.
     */
    private List<MessageFilter> branches(List<MessageFilter> current, RuleCondition condition) {
        if (condition.negate()) {
            return current;
        }
        // which column of the message table stands for the field of the predicate, null for none of them
        Scope scope = switch (condition.field()) {
            case FROM, FROM_DOMAIN -> Scope.SENDER;
            case SUBJECT -> Scope.SUBJECT;
            case FOLDER -> Scope.FOLDER;
            default -> null;
        };
        boolean textOperand = switch (condition.operator()) {
            case EQUALS, CONTAINS, STARTS_WITH, ENDS_WITH, IN_LIST -> true;
            default -> false;
        };
        if (scope == null || !textOperand) {
            return null;
        }
        List<String> operands = operands(condition);
        if (operands.isEmpty() || operands.size() > MAX_SCOPES) {
            return null;
        }
        List<MessageFilter> widened = new ArrayList<>();
        for (MessageFilter branch : current) {
            for (String operand : operands) {
                MessageFilter narrowed = narrow(branch, scope, operand);
                if (narrowed == null) {
                    return null;
                }
                widened.add(narrowed);
            }
        }
        return widened.size() <= MAX_SCOPES ? widened : null;
    }

    /** The operands of one predicate: the whole value, or every entry of the list an IN_LIST holds. */
    private static List<String> operands(RuleCondition condition) {
        String value = condition.value() == null ? "" : condition.value().trim();
        if (value.isEmpty()) {
            return List.of();
        }
        if (condition.operator() != RuleCondition.Operator.IN_LIST) {
            return List.of(value);
        }
        List<String> entries = new ArrayList<>();
        for (String candidate : value.split("[,\\n;]")) {
            String trimmed = candidate.trim();
            if (!trimmed.isEmpty() && !entries.contains(trimmed)) {
                entries.add(trimmed);
            }
        }
        return entries;
    }

    /**
     * A branch with one more needle. Replacing the needle of a column is safe: the second LIKE of an AND of two
     * conditions on the same column is still a superset of what both together will match. A {@code FOLDER}
     * needle has no such margin - the folder has to exist for the branch to mean anything - so a code the
     * folder table does not have drops the whole scope and leaves the snapshot wide.
     */
    private MessageFilter narrow(MessageFilter branch, Scope scope, String operand) {
        Long folderId = scope == Scope.FOLDER ? folderId(operand) : branch.folderId();
        if (scope == Scope.FOLDER && folderId == null) {
            return null;
        }
        return MessageFilter.builder()
                .folderId(folderId)
                .sender(scope == Scope.SENDER ? operand : branch.sender())
                .subject(scope == Scope.SUBJECT ? operand : branch.subject())
                .build();
    }

    /** The id of a folder code, {@code null} when the operator renamed or deleted the folder away. */
    private Long folderId(String code) {
        return folderRepository.findByCode(code).map(VirtualFolder::id).orElse(null);
    }

    /**
     * The first folder code of an operand list the folder table does not have, {@code null} when every one of
     * them names a folder. A template scoped to a folder that was renamed away answers nothing forever, and the
     * operator learns that at the save rather than from an empty table.
     */
    private String unknownFolderCode(String value) {
        for (String candidate : value.split("[,\\n;]")) {
            String code = candidate.trim();
            if (!code.isEmpty() && folderId(code) == null) {
                return code;
            }
        }
        return null;
    }

    /** The codes of the folders a stored message is filed in, which is what a {@code FOLDER} predicate reads. */
    private List<String> folderCodesOf(long messageId) {
        return messageFolders.findByMessage(messageId).stream()
                .map(MessageFolderRepository.FolderLink::code)
                .filter(code -> code != null && !code.isBlank())
                .toList();
    }

    /** Which part of the message table a predicate is folded into. */
    private enum Scope {
        SENDER, SUBJECT, FOLDER
    }

    private ReportDefinition build(ReportForm form, Instant createdAt, Instant updatedAt) {
        List<ReportField> fields = toFields(form);
        return ReportDefinition.builder()
                .id(form.getId())
                .code(form.getCode().trim().toLowerCase(Locale.ROOT))
                .name(form.getName().trim())
                .enabled(form.isEnabled())
                .priority(form.getPriority() == null ? 100 : form.getPriority())
                .matchMode(form.getMatchMode() == null ? MailRule.MatchMode.ALL : form.getMatchMode())
                .linkField(blank(form.getLinkField()) ? null : form.getLinkField().trim())
                .linkBase(blank(form.getLinkBase()) ? null : form.getLinkBase().trim())
                .rowPattern(blank(form.getRowPattern()) ? null : form.getRowPattern().trim())
                .conditions(toConditions(form))
                .fields(fields)
                .createdAt(createdAt)
                .updatedAt(updatedAt)
                .build();
    }

    private void validateLink(ReportForm form, Map<String, MessageRef> errors) {
        if (blank(form.getLinkField())) {
            return;
        }
        String link = form.getLinkField().trim();
        boolean known = form.getFields() != null && form.getFields().stream()
                .filter(row -> row != null && !blank(row.getFieldKey()))
                .anyMatch(row -> link.equalsIgnoreCase(row.getFieldKey().trim()));
        if (!known) {
            errors.put("linkField", MessageRef.of("field.report.linkUnknown", link));
        }
    }

    private void validateRows(ReportForm form, Map<String, MessageRef> errors) {
        if (!blank(form.getRowPattern()) && !compiles(form.getRowPattern())) {
            errors.put("rowPattern", MessageRef.of("field.report.rowPatternBad"));
        }
        if (!blank(form.getLinkBase()) && !ReportDefinition.isAddress(form.getLinkBase().trim())) {
            errors.put("linkBase", MessageRef.of("field.report.linkBaseBad", form.getLinkBase().trim()));
        }
    }

    private Map<String, MessageRef> validateConditions(ReportForm form) {
        Map<String, MessageRef> errors = new LinkedHashMap<>();
        List<RuleForm.ConditionRow> rows = form.getConditions() == null ? List.of() : form.getConditions();
        int filled = 0;
        for (int i = 0; i < rows.size(); i++) {
            RuleForm.ConditionRow row = rows.get(i);
            if (row == null || (blank(row.getField()) && blank(row.getOperator()) && blank(row.getValue()))) {
                continue;
            }
            filled++;
            int position = i + 1;
            RuleCondition.Field field;
            RuleCondition.Operator operator;
            try {
                field = RuleCondition.Field.valueOf(row.getField());
                operator = RuleCondition.Operator.valueOf(row.getOperator());
            } catch (IllegalArgumentException | NullPointerException e) {
                errors.put("conditions", MessageRef.of("field.rule.conditionUnknown", position));
                continue;
            }
            String value = row.getValue() == null ? "" : row.getValue().trim();
            if (field != RuleCondition.Field.HAS_HTML && value.isEmpty()) {
                errors.put("conditions", MessageRef.of("field.rule.conditionValue", position));
                continue;
            }
            if ((field == RuleCondition.Field.SIZE || field == RuleCondition.Field.ATTACHMENT_COUNT)
                    && !isNumeric(value)) {
                errors.put("conditions", MessageRef.of("field.rule.conditionNumeric", position, value));
                continue;
            }
            if (operator == RuleCondition.Operator.REGEX && !compiles(value)) {
                errors.put("conditions", MessageRef.of("field.rule.conditionRegex", position));
            }
            // only an operand that is a folder code itself can be checked against the folder table
            if (field == RuleCondition.Field.FOLDER
                    && (operator == RuleCondition.Operator.EQUALS || operator == RuleCondition.Operator.IN_LIST)) {
                String unknown = unknownFolderCode(value);
                if (unknown != null) {
                    errors.put("conditions", MessageRef.of("field.report.folderUnknown", position, unknown));
                }
            }
        }
        // a report without predicates would answer nothing about anything, and the evaluator says so
        if (filled == 0) {
            errors.put("conditions", MessageRef.of("field.rule.conditionsMissing"));
        }
        return errors;
    }

    private Map<String, MessageRef> validateColumns(ReportForm form) {
        // the errors are reported under "fields", the name of the list the editor binds, so the template can
        // show them with *{fields} rather than under a key that is not a property of the form
        Map<String, MessageRef> errors = new LinkedHashMap<>();
        List<ReportForm.ColumnRow> rows = form.getFields() == null ? List.of() : form.getFields();
        Set<String> keys = new HashSet<>();
        int filled = 0;
        for (int i = 0; i < rows.size(); i++) {
            ReportForm.ColumnRow row = rows.get(i);
            if (row == null || (blank(row.getFieldKey()) && blank(row.getLabel()) && blank(row.getPattern()))) {
                continue;
            }
            filled++;
            int position = i + 1;
            String key = row.getFieldKey() == null ? "" : row.getFieldKey().trim().toLowerCase(Locale.ROOT);
            if (!FIELD_KEY.matcher(key).matches()) {
                errors.put("fields", MessageRef.of("field.report.columnKey", position));
                continue;
            }
            if (!keys.add(key)) {
                errors.put("fields", MessageRef.of("field.report.columnKeyDuplicated", key));
                continue;
            }
            if (blank(row.getLabel())) {
                errors.put("fields", MessageRef.of("field.report.columnLabel", key));
                continue;
            }
            ReportField.Source source;
            try {
                source = ReportField.Source.valueOf(row.getSource());
            } catch (IllegalArgumentException | NullPointerException e) {
                errors.put("fields", MessageRef.of("field.report.columnUnknown", position));
                continue;
            }
            if (source.needsHeaderName() && blank(row.getHeaderName())) {
                errors.put("fields", MessageRef.of("field.report.columnHeader", key));
                continue;
            }
            if (blank(row.getPattern())) {
                errors.put("fields", MessageRef.of("field.report.columnPattern", key));
                continue;
            }
            Pattern pattern;
            try {
                pattern = Pattern.compile(row.getPattern());
            } catch (PatternSyntaxException e) {
                errors.put("fields", MessageRef.of("field.report.columnPattern", key));
                continue;
            }
            int group = row.getGroupNo() == null ? 1 : row.getGroupNo();
            if (group < 0 || group > pattern.matcher("").groupCount()) {
                errors.put("fields", MessageRef.of("field.report.columnGroup", key, group));
            }
        }
        if (filled == 0) {
            errors.put("fields", MessageRef.of("field.report.columnsMissing"));
        }
        return errors;
    }

    private static List<RuleCondition> toConditions(ReportForm form) {
        List<RuleCondition> conditions = new ArrayList<>();
        List<RuleForm.ConditionRow> rows = form.getConditions() == null ? List.of() : form.getConditions();
        int position = 0;
        for (RuleForm.ConditionRow row : rows) {
            if (row == null || (blank(row.getField()) && blank(row.getOperator()) && blank(row.getValue()))) {
                continue;
            }
            conditions.add(new RuleCondition(null, 0L,
                    RuleCondition.Field.valueOf(row.getField()),
                    RuleCondition.Operator.valueOf(row.getOperator()),
                    row.getValue() == null ? "" : row.getValue().trim(),
                    row.isCaseSensitive(), row.isNegate(), position++));
        }
        return conditions;
    }

    private static List<ReportField> toFields(ReportForm form) {
        List<ReportField> fields = new ArrayList<>();
        List<ReportForm.ColumnRow> rows = form.getFields() == null ? List.of() : form.getFields();
        int position = 0;
        for (ReportForm.ColumnRow row : rows) {
            if (row == null || (blank(row.getFieldKey()) && blank(row.getLabel()) && blank(row.getPattern()))) {
                continue;
            }
            fields.add(new ReportField(null, 0L,
                    row.getFieldKey().trim().toLowerCase(Locale.ROOT),
                    row.getLabel().trim(),
                    ReportField.Source.valueOf(row.getSource()),
                    blank(row.getHeaderName()) ? null : row.getHeaderName().trim(),
                    row.getPattern(),
                    row.getGroupNo() == null ? 1 : row.getGroupNo(),
                    blank(row.getPick()) ? ReportField.Pick.FIRST : ReportField.Pick.valueOf(row.getPick()),
                    row.getSeparator() == null ? ", " : row.getSeparator(),
                    row.isRequired(), position++));
        }
        return fields;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static boolean isNumeric(String value) {
        try {
            Long.parseLong(value);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean compiles(String value) {
        try {
            Pattern.compile(value);
            return true;
        } catch (PatternSyntaxException e) {
            return false;
        }
    }

    public record ColumnResult(String fieldKey, String label, String source, String value, boolean matched,
                               boolean required) {
    }

    /**
     * One row the template took from the message, in the order the message carried it.
     */
    public record TestRow(int rowNo, List<ColumnResult> columns) {
    }

    public record ReportTestResult(boolean matched, String summary, String definition, List<TestRow> rows) {
    }
}
