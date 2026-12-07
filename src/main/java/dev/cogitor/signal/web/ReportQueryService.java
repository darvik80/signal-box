package dev.cogitor.signal.web;

import dev.cogitor.signal.domain.ReportDefinition;
import dev.cogitor.signal.domain.ReportField;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.repository.MessageReportRepository;
import dev.cogitor.signal.repository.MessageReportRepository.RowKey;
import dev.cogitor.signal.repository.MessageReportRepository.RowView;
import dev.cogitor.signal.repository.MessageReportRepository.Stat;
import dev.cogitor.signal.repository.MessageReportRepository.Value;
import dev.cogitor.signal.repository.ReportRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The read side of the Reports pages: the cards of the list, one page of a report table and the CSV of the
 * same rows.
 *
 * <p>Everything here is a query over stored values, never over the archive: the extraction already happened in
 * the batch run, so a column can be sorted, filtered and exported without reading a single EML.
 */
@Service
@RequiredArgsConstructor
public class ReportQueryService {

    public static final int DEFAULT_PAGE_SIZE = 50;
    public static final int MAX_PAGE_SIZE = 200;
    /** A download is the report the reader was looking at, not a dump of the archive. */
    public static final int MAX_CSV_ROWS = 20_000;
    /** The name the date column sorts on; it is not a column of a template, so it maps to no field key. */
    public static final String DATE_SORT = "receivedAt";

    private final ReportRepository reports;
    private final MessageReportRepository answers;
    private final UiText text;

    public ReportDefinition require(long id) {
        return reports.findById(id).orElseThrow(() -> notFound(id));
    }

    public List<ReportCard> cards() {
        Map<Long, Stat> stats = answers.statsByReport();
        return reports.findAll().stream()
                .map(report -> new ReportCard(report, stats.getOrDefault(report.id(), Stat.empty())))
                .toList();
    }

    /**
     * One page of the table of one report, with the columns the template defines and the columns that stayed
     * empty for a row kept apart - the second kind is what an operator has to notice.
     */
    public ReportTable table(long reportId, Filters filters, int page, int size) {
        ReportDefinition report = require(reportId);
        int pageSize = size < 1 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        int currentPage = Math.max(page, 1);
        String sort = sortableKey(report, filters.sort());
        long total = answers.countRows(reportId, filters.freeText(), filters.sinceStart(), filters.untilEnd(),
                filters.onlyIncomplete(), filters.showClosed());
        int totalPages = (int) Math.max(1, (total + pageSize - 1) / pageSize);
        List<RowView> rows = answers.rows(reportId, filters.freeText(), filters.sinceStart(),
                filters.untilEnd(), filters.onlyIncomplete(), filters.showClosed(), sort, filters.descending(),
                pageSize, (currentPage - 1) * pageSize);
        return new ReportTable(report, columns(report, sort, filters), pageRows(report, rows),
                currentPage, pageSize, total, totalPages, filters.query(),
                filters.queryWith(DATE_SORT, sort != null || !filters.descending()), sort == null,
                sort != null || filters.descending());
    }

    /**
     * The same rows as comma separated text, one line per answer, in the order of the table the reader is
     * looking at. The fixed first columns carry the reference back to the original message, and a report that
     * splits its messages names which piece of it the line is.
     */
    public String csv(long reportId, Filters filters) {
        ReportDefinition report = require(reportId);
        String sort = sortableKey(report, filters.sort());
        List<RowView> rows = answers.rows(reportId, filters.freeText(), filters.sinceStart(),
                filters.untilEnd(), filters.onlyIncomplete(), filters.showClosed(), sort, filters.descending(),
                MAX_CSV_ROWS, 0);
        List<ReportField> fields = fieldsOf(report);
        boolean numbered = report.splits();
        StringBuilder csv = new StringBuilder();
        appendRow(csv, header(fields, numbered));
        for (TableRow row : pageRows(report, rows)) {
            List<String> cells = new ArrayList<>();
            cells.add(String.valueOf(row.row().messageId()));
            if (numbered) {
                cells.add(String.valueOf(row.row().rowNo()));
            }
            cells.add(String.valueOf(row.row().receivedAt()));
            cells.add(row.row().subject());
            cells.add(row.row().fromAddr());
            cells.add(row.complete() ? "complete" : "incomplete");
            for (ReportField field : fields) {
                cells.add(row.value(field.fieldKey()));
            }
            appendRow(csv, cells);
        }
        return csv.toString();
    }

    /**
     * The columns the table offers, each carrying the link that would sort on it. Sorting is a query parameter
     * rather than a script: a table page stays a URL that can be shared or bookmarked.
     */
    private String sortHref(ReportDefinition report, Filters filters, String key, boolean descending) {
        return "/reports/" + report.id() + filters.queryWith(key, descending);
    }

    private List<Column> columns(ReportDefinition report, String sort, Filters filters) {
        List<Column> columns = new ArrayList<>();
        for (ReportField field : fieldsOf(report)) {
            boolean sorted = field.fieldKey().equals(sort);
            // the first click asks for the smallest value, the next one turns the column around
            boolean next = sorted && !filters.descending();
            columns.add(new Column(field.fieldKey(), field.label(), field.required(), sorted, next,
                    sortHref(report, filters, field.fieldKey(), next)));
        }
        return columns;
    }

    /**
     * Only a column the template defines can be sorted on; anything else - a hand edited query string included -
     * falls back to the newest messages first.
     */
    private static String sortableKey(ReportDefinition report, String requested) {
        if (requested == null || requested.isBlank() || DATE_SORT.equals(requested)) {
            return null;
        }
        String key = requested.trim();
        return report.fieldByKey(key) == null ? null : key;
    }

    /**
     * The page at two queries: the joined answer rows first, then every stored value of exactly those messages.
     * The values are read per answer row, so two projects of one digest never share a cell.
     */
    private List<TableRow> pageRows(ReportDefinition report, List<RowView> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        List<Long> ids = rows.stream().map(RowView::messageId).toList();
        Map<RowKey, List<Value>> stored = answers.valuesFor(report.id(), ids);
        List<ReportField> fields = fieldsOf(report);
        List<TableRow> items = new ArrayList<>();
        for (RowView row : rows) {
            Map<String, Value> byKey = new LinkedHashMap<>();
            for (Value value : stored.getOrDefault(row.key(), List.of())) {
                byKey.put(value.fieldKey(), value);
            }
            Map<String, String> values = new LinkedHashMap<>();
            List<String> missing = new ArrayList<>();
            for (ReportField field : fields) {
                Value value = byKey.get(field.fieldKey());
                String cell = value == null ? null : value.value();
                if (cell != null && !cell.isBlank()) {
                    values.put(field.fieldKey(), cell);
                }
                if (value == null || !value.matched()) {
                    missing.add(field.fieldKey());
                }
            }
            items.add(new TableRow(row, Map.copyOf(values), List.copyOf(missing),
                    linkOf(report, values)));
        }
        return items;
    }

    /**
     * The address the row points at, which is the link column of the template read through the base the report
     * carries: a digest of projects spells its links as paths, and a path is only a link from a host.
     */
    private static String linkOf(ReportDefinition report, Map<String, String> values) {
        String key = report.linkField();
        return key == null ? null : report.link(values.get(key));
    }

    private static List<ReportField> fieldsOf(ReportDefinition report) {
        return report.fields() == null ? List.of() : report.fields();
    }

    /** The fixed first columns, then the columns of the template in editor order. */
    private static List<String> header(List<ReportField> fields, boolean numbered) {
        List<String> cells = new ArrayList<>();
        cells.add("ID");
        if (numbered) {
            cells.add("Row");
        }
        cells.add("Received");
        cells.add("Subject");
        cells.add("Sender");
        cells.add("Complete");
        cells.addAll(fields.stream().map(ReportField::label).toList());
        return cells;
    }

    private static void appendRow(StringBuilder csv, List<String> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                csv.append(',');
            }
            quote(csv, cells.get(i));
        }
        csv.append('\r').append('\n');
    }

    /**
     * A field is quoted when it holds a separator of the format, and a quote inside it is doubled: a value such
     * as a job title with a comma belongs in one cell, not in two.
     */
    private static void quote(StringBuilder csv, String cell) {
        String value = cell == null ? "" : cell;
        boolean needsQuotes = value.indexOf(',') >= 0 || value.indexOf('"') >= 0 || value.indexOf('\n') >= 0
                || value.indexOf('\r') >= 0;
        if (needsQuotes) {
            csv.append('"').append(value.replace("\"", "\"\"")).append('"');
        } else {
            csv.append(value);
        }
    }

    private ResponseStatusException notFound(long id) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, text.of("error.report.notFound", id));
    }

    /**
     * One card of the Reports page: the template and the counters its answers produced.
     */
    public record ReportCard(ReportDefinition report, Stat stat) {

        public boolean outdated() {
            return stat.incomplete() > 0;
        }
    }

    /**
     * A column header: what it is called, whether the table is currently sorted on it, and the link that would
     * sort on it.
     */
    public record Column(String key, String label, boolean required, boolean sorted, boolean descending,
                         String sortHref) {
    }

    /**
     * One message of the report with its answer. {@link #missing()} names the columns that stayed empty, which
     * is how an outdated template becomes visible in the table instead of looking like a quiet message.
     */
    public record TableRow(RowView row, Map<String, String> values, List<String> missing, String link) {

        public String value(String key) {
            return values.get(key);
        }

        public boolean complete() {
            return row.complete();
        }
    }

    /**
     * A page of the table together with the columns it is rendered with.
     */
    public record ReportTable(ReportDefinition report, List<Column> columns, List<TableRow> items, int page,
                              int size, long total, int totalPages, String query, String dateHref,
                              boolean dateSorted, boolean dateDescending) {

        public boolean hasPrevious() {
            return page > 1;
        }

        public boolean hasNext() {
            return page < totalPages;
        }

        public boolean empty() {
            return items.isEmpty();
        }

        /** The rows that did not answer every required column, of this page only. */
        public long incompleteOnPage() {
            return items.stream().filter(item -> !item.complete()).count();
        }
    }

    /**
     * The selection of a report table. The dates are kept as calendar days because a page link has to carry them
     * back to the form exactly as the reader typed them.
     *
     * <p>Both flags widen what the reader sees rather than narrow it, and both default to off: the table of a
     * report is the work it still asks for, so rows of closed mail and half-answered rows are the exception a
     * reader has to reach for.
     */
    public record Filters(String freeText, LocalDate since, LocalDate until, boolean onlyIncomplete,
                          boolean showClosed, String sort, boolean descending) {

        /**
         * Normalises what a query string may hold: blanks become absent, and the date column - which is the
         * order of everything that is not a column of the template - starts at the newest row. A filter form
         * posts the current sort in hidden fields, and an untouched hidden field is an empty string.
         */
        public Filters {
            freeText = blank(freeText) ? null : freeText.trim();
            sort = blank(sort) ? null : sort.trim();
            if (sort == null) {
                descending = true;
            }
        }

        public Instant sinceStart() {
            return since == null ? null : since.atStartOfDay(ZoneOffset.UTC).toInstant();
        }

        public Instant untilEnd() {
            return until == null ? null : until.atTime(23, 59, 59).toInstant(ZoneOffset.UTC);
        }

        /** The current selection as a query string, in the shape the pagination links append to. */
        public String query() {
            return queryWith(sort, descending);
        }

        /** The selection with another column sorted, so a header can offer its opposite direction. */
        public String queryWith(String sortKey, boolean descendingSort) {
            StringBuilder query = new StringBuilder();
            append(query, "q", freeText);
            append(query, "since", since);
            append(query, "until", until);
            append(query, "onlyIncomplete", onlyIncomplete ? Boolean.TRUE : null);
            append(query, "showClosed", showClosed ? Boolean.TRUE : null);
            append(query, "sort", sortKey == null || sortKey.isBlank() ? null : sortKey);
            append(query, "desc", sortKey == null || sortKey.isBlank() ? null : descendingSort);
            return query.isEmpty() ? "" : "?" + query;
        }

        private static void append(StringBuilder query, String name, Object value) {
            if (value == null) {
                return;
            }
            if (!query.isEmpty()) {
                query.append('&');
            }
            query.append(name).append('=')
                    .append(URLEncoder.encode(String.valueOf(value), StandardCharsets.UTF_8));
        }

        private static boolean blank(String value) {
            return value == null || value.isBlank();
        }
    }
}
