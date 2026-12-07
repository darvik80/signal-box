package dev.cogitor.signal.mcp.tool;

import dev.cogitor.signal.batch.JobLaunchService;
import dev.cogitor.signal.config.AppProperties;
import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.ReportDefinition;
import dev.cogitor.signal.domain.ReportField;
import dev.cogitor.signal.domain.RuleCondition;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.repository.MessageReportRepository;
import dev.cogitor.signal.repository.MessageReportRepository.RowView;
import dev.cogitor.signal.repository.MessageReportRepository.Stat;
import dev.cogitor.signal.util.Times;
import dev.cogitor.signal.web.MessageQueryService;
import dev.cogitor.signal.web.ReportForm;
import dev.cogitor.signal.web.ReportQueryService;
import dev.cogitor.signal.web.ReportQueryService.Filters;
import dev.cogitor.signal.web.ReportService;
import dev.cogitor.signal.web.RuleForm;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Reports page over MCP: the templates, the table of values they extracted, and the two actions that change
 * either - editing a template and letting the job answer the stored rows with it again.
 *
 * <p>A machine caller reads the same answers the browser shows, because both read the stored values and nobody
 * opens an EML file here. That is also why the rows carry their {@code missing} columns: a template that stopped
 * matching has to be visible without asking for the archive.
 */
@Component
@RequiredArgsConstructor
public class ReportTools implements McpToolProvider {

    private final ReportService reports;
    private final ReportQueryService table;
    private final MessageReportRepository answers;
    private final AppProperties properties;
    private final UiText text;

    @Override
    public List<McpTool> tools() {
        return List.of(
                McpTool.read("reports_list", "tool.report.list", args -> {
                    Map<Long, Stat> stats = answers.statsByReport();
                    List<Map<String, Object>> rows = reports.findAll().stream()
                            .map(report -> reportRow(report, stats.getOrDefault(report.id(), Stat.empty())))
                            .toList();
                    return McpRows.list("reports", rows);
                }),

                McpTool.read("reports_get", "tool.report.get", args -> {
                    ReportDefinition report = reports.require(args.requiredId("id"));
                    return reportRow(report, answers.statsByReport().getOrDefault(report.id(), Stat.empty()));
                }, McpParam.integer("id", true, "tool.param.id")),

                McpTool.read("reports_rows", "tool.report.rows", args -> {
                    long id = args.requiredId("id");
                    Filters filters = new Filters(args.string("q"), null, null,
                            args.flag("onlyIncomplete", false), args.flag("showClosed", false),
                            args.text("sort", null), args.flag("descending", false));
                    ReportQueryService.ReportTable page = table.table(id, filters,
                            args.integer("page", 1), args.integer("size", ReportQueryService.DEFAULT_PAGE_SIZE));
                    return rowsView(page);
                }, ROW_FIELDS),

                McpTool.write("reports_create", "tool.report.create", args -> {
                    ReportForm form = new ReportForm();
                    form.setCode(args.required("code"));
                    apply(form, args, true);
                    McpToolException.reject(reports.validate(form), text);
                    long id = reports.create(form);
                    return reportRow(reports.require(id), Stat.empty());
                }, templateFields(true)),

                McpTool.write("reports_update", "tool.report.update", args -> {
                    long id = args.requiredId("id");
                    ReportForm form = reports.formFor(id);
                    if (args.present("code")) {
                        form.setCode(args.text("code", form.getCode()));
                    }
                    apply(form, args, false);
                    McpToolException.reject(reports.validate(form), text);
                    reports.update(id, form);
                    return reportRow(reports.require(id), Stat.empty());
                }, templateFields(false)),

                McpTool.remove("reports_delete", "tool.report.delete", args -> {
                    long id = args.requiredId("id");
                    String name = reports.require(id).name();
                    reports.delete(id);
                    return Map.of("message", text.of("flash.report.deleted", name), "id", id);
                }, McpParam.integer("id", true, "tool.param.id")),

                McpTool.run("reports_toggle", "tool.report.toggle", args -> {
                    long id = args.requiredId("id");
                    boolean enabled = reports.toggle(id);
                    return Map.of("message",
                            text.of(enabled ? "flash.report.enabled" : "flash.report.disabled"),
                            "id", id, "enabled", enabled);
                }, McpParam.integer("id", true, "tool.param.id")),

                McpTool.run("reports_reextract", "tool.report.reextract", args -> {
                    long id = args.requiredId("id");
                    var bulk = reports.reExtract(id, args.integer("limit",
                            MessageQueryService.DEFAULT_BULK_REPROCESS));
                    Map<String, Object> row = outcome(bulk.outcome());
                    row.put("id", id);
                    row.put("queued", bulk.queued());
                    row.put("matched", bulk.matched());
                    row.put("truncated", bulk.truncated());
                    if (bulk.queued() == 0) {
                        row.put("message", text.of("flash.report.noRows"));
                    }
                    return row;
                },
                        McpParam.integer("id", true, "tool.param.id"),
                        McpParam.integer("limit", false, "tool.param.limit")));
    }

    /**
     * The columns of the table are part of the answer: a caller that reads {@code values} has to know which keys
     * exist and which of them the template requires.
     */
    private static final List<McpParam> ROW_FIELDS = List.of(
            McpParam.integer("id", true, "tool.param.id"),
            McpParam.string("q", false, "tool.param.query"),
            McpParam.string("sort", false, "tool.param.sort"),
            McpParam.flag("descending", false, "tool.param.descending"),
            McpParam.flag("onlyIncomplete", false, "tool.param.onlyIncomplete"),
            McpParam.flag("showClosed", false, "tool.param.showClosed"),
            McpParam.integer("page", false, "tool.param.page"),
            McpParam.integer("size", false, "tool.param.size"));

    private static List<McpParam> templateFields(boolean creating) {
        List<McpParam> fields = new ArrayList<>(List.of(
                McpParam.string("name", true, "tool.param.name"),
                McpParam.flag("enabled", false, "tool.param.enabled"),
                McpParam.integer("priority", false, "tool.param.priority"),
                McpParam.choice("matchMode", false, "tool.param.matchMode", MailRule.MatchMode.class),
                McpParam.string("linkField", false, "tool.param.linkField"),
                McpParam.string("linkBase", false, "tool.param.linkBase"),
                McpParam.string("rowPattern", false, "tool.param.rowPattern"),
                McpParam.objects("conditions", creating, "tool.param.conditions",
                        McpParam.choice("field", true, "tool.param.field", RuleCondition.Field.class),
                        McpParam.choice("operator", true, "tool.param.operator", RuleCondition.Operator.class),
                        McpParam.string("value", false, "tool.param.value"),
                        McpParam.flag("caseSensitive", false, "tool.param.caseSensitive"),
                        McpParam.flag("negate", false, "tool.param.negate")),
                McpParam.objects("fields", creating, "tool.param.fields",
                        McpParam.string("fieldKey", true, "tool.param.fieldKey"),
                        McpParam.string("label", true, "tool.param.label"),
                        McpParam.choice("source", true, "tool.param.source", ReportField.Source.class),
                        McpParam.string("headerName", false, "tool.param.headerName"),
                        McpParam.string("pattern", true, "tool.param.pattern"),
                        McpParam.integer("groupNo", false, "tool.param.groupNo"),
                        McpParam.choice("pick", false, "tool.param.pick", ReportField.Pick.class),
                        McpParam.string("separator", false, "tool.param.separator"),
                        McpParam.flag("required", false, "tool.param.required"))));
        if (creating) {
            fields.add(0, McpParam.string("code", true, "tool.param.reportCode"));
        } else {
            fields.add(0, McpParam.integer("id", true, "tool.param.id"));
            fields.add(1, McpParam.string("code", false, "tool.param.reportCode"));
        }
        return fields;
    }

    /**
     * A report is submitted with its whole column list: the position of a column is part of the table it
     * produces, so rows cannot be patched one at a time.
     */
    private void apply(ReportForm form, McpArgs args, boolean creating) {
        form.setName(args.text("name", form.getName()));
        form.setEnabled(args.flag("enabled", form.isEnabled()));
        form.setPriority(args.integer("priority", form.getPriority()));
        form.setMatchMode(args.choice("matchMode", MailRule.MatchMode.class, form.getMatchMode()));
        if (creating || args.present("linkField")) {
            form.setLinkField(args.text("linkField", null));
        }
        if (creating || args.present("linkBase")) {
            form.setLinkBase(args.text("linkBase", null));
        }
        if (creating || args.present("rowPattern")) {
            form.setRowPattern(args.text("rowPattern", null));
        }
        List<Map<String, Object>> conditions = args.rows("conditions");
        if (!conditions.isEmpty()) {
            form.setConditions(conditions.stream().map(row -> condition(args.child(row))).toList());
        }
        List<Map<String, Object>> columns = args.rows("fields");
        if (!columns.isEmpty() || creating) {
            form.setFields(columns.stream().map(row -> column(args.child(row))).toList());
        }
    }

    private RuleForm.ConditionRow condition(McpArgs row) {
        RuleForm.ConditionRow condition = new RuleForm.ConditionRow();
        condition.setField(row.text("field", condition.getField()));
        condition.setOperator(row.text("operator", condition.getOperator()));
        condition.setValue(row.text("value", null));
        condition.setCaseSensitive(row.flag("caseSensitive", false));
        condition.setNegate(row.flag("negate", false));
        return condition;
    }

    private ReportForm.ColumnRow column(McpArgs row) {
        ReportForm.ColumnRow column = new ReportForm.ColumnRow();
        column.setFieldKey(row.text("fieldKey", null));
        column.setLabel(row.text("label", null));
        column.setSource(row.choice("source", ReportField.Source.class, ReportField.Source.SUBJECT).name());
        column.setHeaderName(row.text("headerName", null));
        column.setPattern(row.text("pattern", null));
        column.setGroupNo(row.integer("groupNo", column.getGroupNo()));
        column.setPick(row.choice("pick", ReportField.Pick.class, ReportField.Pick.FIRST).name());
        column.setSeparator(row.text("separator", column.getSeparator()));
        column.setRequired(row.flag("required", false));
        return column;
    }

    private Map<String, Object> reportRow(ReportDefinition report, Stat stat) {
        Map<String, Object> row = McpRows.view(report);
        row.put("definition", report.definition());
        row.put("columns", report.fields().stream().map(ReportField::describe).toList());
        row.put("rows", stat.total());
        row.put("incomplete", stat.incomplete());
        row.put("lastExtractedAt", Times.write(stat.lastAt()));
        return row;
    }

    private Map<String, Object> rowsView(ReportQueryService.ReportTable page) {
        int limit = properties.mcp().outputLimit();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("reportId", page.report().id());
        result.put("code", page.report().code());
        result.put("fields", page.report().fields().stream().map(field -> {
            Map<String, Object> column = new LinkedHashMap<>();
            column.put("key", field.fieldKey());
            column.put("label", field.label());
            column.put("source", field.source().name());
            column.put("required", field.required());
            return column;
        }).toList());
        result.put("page", page.page());
        result.put("size", page.size());
        result.put("total", page.total());
        result.put("totalPages", page.totalPages());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ReportQueryService.TableRow item : page.items()) {
            RowView row = item.row();
            Map<String, Object> values = new LinkedHashMap<>();
            item.values().forEach((key, value) -> values.put(key, McpRows.truncate(value, limit)));
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("messageId", row.messageId());
            line.put("rowNo", row.rowNo());
            line.put("receivedAt", Times.write(row.receivedAt()));
            line.put("subject", row.subject());
            line.put("from", row.fromAddr());
            line.put("link", item.link());
            line.put("complete", item.complete());
            line.put("values", values);
            line.put("missing", item.missing());
            rows.add(line);
        }
        result.put("rows", rows);
        result.put("count", rows.size());
        return result;
    }

    private static Map<String, Object> outcome(JobLaunchService.LaunchOutcome launch) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("message", launch == null ? null : launch.message());
        row.put("started", launch != null && launch.started());
        row.put("executionId", launch == null ? null : launch.executionId());
        return row;
    }
}
