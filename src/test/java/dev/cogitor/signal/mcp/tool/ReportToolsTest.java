package dev.cogitor.signal.mcp.tool;

import dev.cogitor.signal.config.AppProperties;
import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.ReportDefinition;
import dev.cogitor.signal.domain.ReportField;
import dev.cogitor.signal.domain.RuleCondition;
import dev.cogitor.signal.domain.TokenScope;
import dev.cogitor.signal.i18n.MessageRef;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.repository.MessageReportRepository;
import dev.cogitor.signal.repository.MessageReportRepository.RowView;
import dev.cogitor.signal.repository.MessageReportRepository.Stat;
import dev.cogitor.signal.util.Json;
import dev.cogitor.signal.web.MessageQueryService;
import dev.cogitor.signal.web.ReportForm;
import dev.cogitor.signal.web.ReportQueryService;
import dev.cogitor.signal.web.ReportQueryService.Column;
import dev.cogitor.signal.web.ReportQueryService.Filters;
import dev.cogitor.signal.web.ReportQueryService.ReportTable;
import dev.cogitor.signal.web.ReportQueryService.TableRow;
import dev.cogitor.signal.web.ReportService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A report table as a machine reads it.
 *
 * <p>The browser shows the same rows, so the point of the tools is not another projection but the guarantee that
 * a caller gets what the reader sees: the columns the template defines, the value each one produced and, just as
 * important, the list of columns that produced nothing. A truncated value is still reported with the two numbers
 * that say how much was cut.
 */
class ReportToolsTest {

    private static final long REPORT_ID = 3L;

    private final ReportService reports = mock(ReportService.class);
    private final ReportQueryService table = mock(ReportQueryService.class);
    private final MessageReportRepository answers = mock(MessageReportRepository.class);
    private final UiText text = mock(UiText.class);
    private final ReportTools tools = new ReportTools(reports, table, answers,
            new AppProperties(null, null, null, null, null, new AppProperties.Mcp(true, "/mcp", 20)), text);

    @Test
    void theRowsAreHandedOverTogetherWithTheColumnsThatProducedThem() throws Exception {
        when(table.table(eq(REPORT_ID), any(Filters.class), anyInt(), anyInt())).thenReturn(page());

        JsonNode row = call("reports_rows", Map.of("id", REPORT_ID));

        assertThat(row.path("code").asString()).isEqualTo("linkedin-easy-apply");
        assertThat(row.path("total").asInt()).isEqualTo(2);
        assertThat(row.path("count").asInt()).isEqualTo(2);
        assertThat(row.at("/fields").get(0).path("key").asString()).isEqualTo("position");
        assertThat(row.at("/fields").get(0).path("required").asBoolean()).isTrue();
        assertThat(row.at("/fields").get(1).path("source").asString()).isEqualTo("LINK");
        JsonNode first = row.at("/rows").get(0);
        assertThat(first.path("messageId").asLong()).isEqualTo(7L);
        assertThat(first.path("complete").asBoolean()).isTrue();
        assertThat(first.path("link").asString()).isEqualTo("https://linkedin.com/jobs/view/1");
        assertThat(first.at("/missing").size()).isZero();
        // the second row answers one column and says out loud which one it does not
        JsonNode second = row.at("/rows").get(1);
        assertThat(second.path("complete").asBoolean()).isFalse();
        assertThat(second.at("/missing").get(0).asString()).isEqualTo("apply_link");
    }

    @Test
    void aColumnValueBeyondTheOutputLimitIsReportedAsCut() throws Exception {
        when(table.table(eq(REPORT_ID), any(Filters.class), anyInt(), anyInt())).thenReturn(page());

        JsonNode row = call("reports_rows", Map.of("id", REPORT_ID));

        String position = row.at("/rows/1/values/position").asString();
        assertThat(position).hasSize(23).endsWith("...");
    }

    /**
     * The caller selects the rows with the same parameters the table link carries, so a filtered page of the
     * browser and a filtered call cannot mean two different things.
     */
    @Test
    void theCallerChoosesTheFilterAndTheColumnToSortOn() throws Exception {
        when(table.table(anyLong(), any(Filters.class), anyInt(), anyInt())).thenReturn(page());

        call("reports_rows", Map.of("id", REPORT_ID, "q", " Acme ", "sort", "company", "descending", true,
                "onlyIncomplete", true, "page", 2, "size", 10));

        ArgumentCaptor<Filters> filters = ArgumentCaptor.forClass(Filters.class);
        verify(table).table(eq(REPORT_ID), filters.capture(), eq(2), eq(10));
        assertThat(filters.getValue().freeText()).isEqualTo("Acme");
        assertThat(filters.getValue().sort()).isEqualTo("company");
        assertThat(filters.getValue().descending()).isTrue();
        assertThat(filters.getValue().onlyIncomplete()).isTrue();
    }

    @Test
    void theListCarriesTheCountersTheCardsShow() throws Exception {
        when(reports.findAll()).thenReturn(List.of(template()));
        when(answers.statsByReport()).thenReturn(Map.of(REPORT_ID,
                new Stat(REPORT_ID, 7L, 2L, Instant.EPOCH)));

        JsonNode row = call("reports_list", Map.of());

        assertThat(row.path("count").asInt()).isEqualTo(1);
        JsonNode report = row.at("/reports").get(0);
        assertThat(report.path("code").asString()).isEqualTo("linkedin-easy-apply");
        assertThat(report.path("rows").asInt()).isEqualTo(7);
        assertThat(report.path("incomplete").asInt()).isEqualTo(2);
        assertThat(report.path("lastExtractedAt").asString()).isEqualTo("1970-01-01T00:00:00Z");
        // the definition and the columns are rendered so a caller can see what it is looking at
        assertThat(report.path("definition").asString()).isEqualTo("FROM_DOMAIN EQUALS linkedin.com");
        assertThat(report.at("/columns").get(1).asString())
                .isEqualTo("apply_link <- LINK group 1 FIRST");
    }

    @Test
    void aTemplateIsCreatedWithItsPredicatesAndItsColumns() throws Exception {
        when(reports.validate(any())).thenReturn(Map.of());
        when(reports.create(any())).thenReturn(REPORT_ID);
        when(reports.require(REPORT_ID)).thenReturn(template());

        JsonNode row = call("reports_create", Map.of(
                "code", "LinkedIn-Easy-Apply",
                "name", "LinkedIn easy apply",
                "priority", 100,
                "matchMode", "ALL",
                "linkField", "apply_link",
                "conditions", List.of(Map.of("field", "FROM_DOMAIN", "operator", "EQUALS",
                        "value", "linkedin.com")),
                "fields", List.of(
                        Map.of("fieldKey", "position", "label", "Position", "source", "SUBJECT",
                                "pattern", "job: (.+)", "required", true),
                        Map.of("fieldKey", "apply_link", "label", "Apply", "source", "LINK",
                                "pattern", "jobs/view/(\\d+)", "required", true))));

        ArgumentCaptor<ReportForm> form = ArgumentCaptor.forClass(ReportForm.class);
        verify(reports).create(form.capture());
        assertThat(form.getValue().getCode()).isEqualTo("LinkedIn-Easy-Apply");
        assertThat(form.getValue().getLinkField()).isEqualTo("apply_link");
        assertThat(form.getValue().getConditions()).singleElement().satisfies(condition ->
                assertThat(condition.getValue()).isEqualTo("linkedin.com"));
        assertThat(form.getValue().getFields()).hasSize(2);
        assertThat(form.getValue().getFields().getFirst().getSource()).isEqualTo("SUBJECT");
        assertThat(form.getValue().getFields().getLast().isRequired()).isTrue();
        assertThat(row.path("id").asLong()).isEqualTo(REPORT_ID);
    }

    @Test
    void aTemplateTheServiceRefusesIsReportedWithTheFieldThatRefusedIt() throws Exception {
        when(reports.validate(any())).thenReturn(Map.of("fields",
                MessageRef.of("field.report.columnKey", 1)));

        assertThatThrownBy(() -> call("reports_create", Map.of(
                "code", "half-written", "name", "Half written",
                "fields", List.of(Map.of("fieldKey", "Bad Key", "label", "Bad", "pattern", "(a)")))))
                .isInstanceOf(McpToolException.class)
                .hasMessageContaining("error.form.invalid")
                .hasMessageContaining("fields");
        verify(reports, never()).create(any());
    }

    @Test
    void anUpdateKeepsWhatTheCallerDidNotSend() throws Exception {
        when(reports.formFor(REPORT_ID)).thenReturn(ReportForm.of(template()));
        when(reports.validate(any())).thenReturn(Map.of());
        when(reports.require(REPORT_ID)).thenReturn(template());

        call("reports_update", Map.of("id", REPORT_ID, "name", "Renamed template"));

        ArgumentCaptor<ReportForm> form = ArgumentCaptor.forClass(ReportForm.class);
        verify(reports).update(eq(REPORT_ID), form.capture());
        assertThat(form.getValue().getName()).isEqualTo("Renamed template");
        // the columns of the template are part of the definition, so they are read back rather than emptied
        assertThat(form.getValue().getFields()).hasSize(2);
        assertThat(form.getValue().getFields().getFirst().getFieldKey()).isEqualTo("position");
        assertThat(form.getValue().getLinkField()).isEqualTo("apply_link");
    }

    @Test
    void anEmptyReExtractSaysSoInsteadOfStartingANothingRun() throws Exception {
        when(reports.reExtract(anyLong(), anyInt()))
                .thenReturn(new MessageQueryService.BulkReprocess(0, 0, null));
        when(text.of("flash.report.noRows")).thenReturn("nothing to answer");

        JsonNode row = call("reports_reextract", Map.of("id", REPORT_ID));

        assertThat(row.path("queued").asInt()).isZero();
        assertThat(row.path("truncated").asBoolean()).isFalse();
        assertThat(row.path("message").asString()).isEqualTo("nothing to answer");
    }

    @Test
    void deletingReportsTheNameThatWentAway() throws Exception {
        when(reports.require(REPORT_ID)).thenReturn(template());
        when(text.of("flash.report.deleted", "LinkedIn easy apply")).thenReturn("gone");

        JsonNode row = call("reports_delete", Map.of("id", REPORT_ID));

        verify(reports).delete(REPORT_ID);
        assertThat(tool("reports_delete").destructive()).isTrue();
        assertThat(row.path("message").asString()).isEqualTo("gone");
        assertThat(row.path("id").asLong()).isEqualTo(REPORT_ID);
    }

    @Test
    void everyReportToolNeedsToKnowWhichReportItMeans() {
        assertThat(List.of("reports_get", "reports_rows", "reports_delete", "reports_toggle",
                "reports_reextract"))
                .allSatisfy(name -> assertThatThrownBy(() -> call(name, Map.of()))
                        .isInstanceOf(McpToolException.class)
                        .hasMessageContaining("error.tool.argumentMissing"));
    }

    @Test
    void theScopesMatchThePagesTheToolsStandFor() {
        assertThat(tools.tools()).hasSize(8);
        assertThat(tool("reports_rows").scope()).isEqualTo(TokenScope.READ);
        assertThat(tool("reports_create").scope()).isEqualTo(TokenScope.WRITE);
        assertThat(tool("reports_toggle").scope()).isEqualTo(TokenScope.RUN);
        assertThat(tool("reports_reextract").scope()).isEqualTo(TokenScope.RUN);
    }

    private JsonNode call(String name, Map<String, Object> arguments) throws Exception {
        return Json.parseObject(Json.write(tool(name).handler().apply(new McpArgs(null, arguments))));
    }

    private McpTool tool(String name) {
        return tools.tools().stream()
                .filter(candidate -> candidate.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static ReportDefinition template() {
        return ReportDefinition.builder()
                .id(REPORT_ID)
                .code("linkedin-easy-apply")
                .name("LinkedIn easy apply")
                .enabled(true)
                .priority(100)
                .matchMode(MailRule.MatchMode.ALL)
                .linkField("apply_link")
                .conditions(List.of(new RuleCondition(null, REPORT_ID, RuleCondition.Field.FROM_DOMAIN,
                        RuleCondition.Operator.EQUALS, "linkedin.com", true, false, 0)))
                .fields(List.of(
                        new ReportField(null, REPORT_ID, "position", "Position", ReportField.Source.SUBJECT,
                                null, "job: (.+)", 1, ReportField.Pick.FIRST, ", ", true, 0),
                        new ReportField(null, REPORT_ID, "apply_link", "Apply", ReportField.Source.LINK,
                                null, "jobs/view/(\\d+)", 1, ReportField.Pick.FIRST, ", ", true, 1)))
                .createdAt(Instant.EPOCH)
                .updatedAt(Instant.EPOCH)
                .build();
    }

    /** Two rows of the same template: one that answered everything, one that lost the apply link. */
    private static ReportTable page() {
        TableRow complete = new TableRow(
                new RowView(7L, 0, Instant.EPOCH, "New job: Senior Engineer", "career@example.org",
                        MailMessage.ReviewStatus.NEW, true, Instant.EPOCH, "Senior Engineer"),
                Map.of("position", "Senior Engineer", "apply_link", "https://linkedin.com/jobs/view/1"),
                List.of(), "https://linkedin.com/jobs/view/1");
        TableRow partial = new TableRow(
                new RowView(8L, 0, Instant.EPOCH, "New job: " + "x".repeat(30), "career@example.org",
                        MailMessage.ReviewStatus.NEW, false, Instant.EPOCH, null),
                Map.of("position", "x".repeat(30)),
                List.of("apply_link"), null);
        return new ReportTable(template(),
                List.of(new Column("position", "Position", true, false, true, "/reports/3?sort=position"),
                        new Column("apply_link", "Apply", true, false, true, "/reports/3?sort=apply_link")),
                List.of(complete, partial), 1, 50, 2, 1, "", "/reports/3?sort=receivedAt&desc=false", true,
                true);
    }
}
