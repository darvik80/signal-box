package dev.cogitor.signal.repository;

import dev.cogitor.signal.repository.MessageReportRepository.Extraction;
import dev.cogitor.signal.repository.MessageReportRepository.Value;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The answers a report got from the archive: one header row per (message, report) and one row per column that
 * was asked about it. Statements live in {@code mybatis/MessageReportRepository.xml}.
 *
 * <p>Values are key-value rows rather than one document per message, because the point of extracting during
 * the batch run is that a column can then be sorted, filtered and exported without reading any EML again. That
 * is also why {@link #replace(Extraction)} deletes the stored keys before writing them: a renamed column must
 * not leave a ghost behind.
 */
@Mapper
public interface MessageReportRepository {

    default void saveAll(Collection<Extraction> extractions) {
        for (Extraction extraction : extractions) {
            replace(extraction);
        }
    }

    /**
     * Stores the answers of one message and retires the enabled reports it no longer belongs to, so a template
     * whose predicates were tightened does not keep showing old hits. A paused template keeps its rows:
     * switching extraction off is not a reason to lose the answers it gave. An empty list therefore means
     * "this message is in no active report", which is why a failed extraction is not written at all.
     */
    default void persist(long messageId, List<Extraction> extractions) {
        List<Long> kept = extractions.stream().map(Extraction::reportId).toList();
        dropOther(messageId, kept);
        dropOtherValues(messageId, kept);
        saveAll(extractions);
    }

    /**
     * Stores one answer set, overwriting whatever this message had for this report. Idempotent, so
     * reprocessing a message is safe the same way a folder link is.
     */
    default void replace(Extraction extraction) {
        putHeader(extraction.messageId(), extraction.reportId(), extraction.complete(), Instant.now(),
                extraction.jobExecutionId());
        clearValues(extraction.messageId(), extraction.reportId());
        List<Value> values = extraction.values();
        for (int i = 0; i < values.size(); i++) {
            addValue(extraction.messageId(), extraction.reportId(), values.get(i), i);
        }
    }

    void putHeader(@Param("messageId") long messageId, @Param("reportId") long reportId,
                   @Param("complete") boolean complete, @Param("now") Instant now,
                   @Param("executionId") long jobExecutionId);

    void dropOther(@Param("messageId") long messageId, @Param("keep") List<Long> keptReportIds);

    void dropOtherValues(@Param("messageId") long messageId, @Param("keep") List<Long> keptReportIds);

    void clearValues(@Param("messageId") long messageId, @Param("reportId") long reportId);

    void addValue(@Param("messageId") long messageId, @Param("reportId") long reportId,
                  @Param("v") Value value, @Param("position") int position);

    default Map<Long, List<Value>> valuesFor(long reportId, Collection<Long> messageIds) {
        Map<Long, List<Value>> byMessage = new LinkedHashMap<>();
        if (messageIds.isEmpty()) {
            return byMessage;
        }
        for (ValueRow row : selectValues(reportId, messageIds)) {
            byMessage.computeIfAbsent(row.messageId(), key -> new ArrayList<>())
                    .add(new Value(row.fieldKey(), row.value(), row.matched()));
        }
        return byMessage;
    }

    /**
     * One page of the report table. {@code sortFieldKey} names a column of the template and may be
     * {@code null}, in which case rows arrive newest first; an unknown key simply sorts on nothing.
     */
    default List<RowView> rows(long reportId, String needle, Instant since, Instant until,
                               boolean onlyIncomplete, String sortFieldKey, boolean descending,
                               int limit, int offset) {
        return selectRows(reportId, needle(needle), since, until, onlyIncomplete, sortFieldKey, descending,
                limit, offset);
    }

    default long countRows(long reportId, String needle, Instant since, Instant until,
                           boolean onlyIncomplete) {
        return countMatching(reportId, needle(needle), since, until, onlyIncomplete);
    }

    List<RowView> selectRows(@Param("reportId") long reportId, @Param("needle") String needle,
                             @Param("since") Instant since, @Param("until") Instant until,
                             @Param("onlyIncomplete") boolean onlyIncomplete,
                             @Param("sortFieldKey") String sortFieldKey,
                             @Param("descending") boolean descending,
                             @Param("limit") int limit, @Param("offset") int offset);

    long countMatching(@Param("reportId") long reportId, @Param("needle") String needle,
                       @Param("since") Instant since, @Param("until") Instant until,
                       @Param("onlyIncomplete") boolean onlyIncomplete);

    List<ValueRow> selectValues(@Param("reportId") long reportId, @Param("ids") Collection<Long> messageIds);

    /**
     * The messages that already belong to the report, newest first and capped, which is the snapshot a
     * re-extract queues.
     */
    List<Long> selectMessageIds(@Param("reportId") long reportId, @Param("limit") int limit);

    List<Stat> selectStats();

    default Map<Long, Stat> statsByReport() {
        Map<Long, Stat> byReport = new LinkedHashMap<>();
        for (Stat stat : selectStats()) {
            byReport.put(stat.reportId(), stat);
        }
        return byReport;
    }

    /**
     * Search operand for the {@code LIKE} patterns of the report table; the wildcards are added in SQL.
     */
    private static String needle(String value) {
        return value == null || value.isBlank() ? null : value.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * One message answered by one template, as the pipeline hands it to the writer.
     */
    public record Extraction(long messageId, long reportId, long jobExecutionId, boolean complete,
                             List<Value> values) {
    }

    /**
     * One column of that answer. {@code matched} is false when the pattern simply did not hit, which is what
     * lets a template be reported as outdated instead of a cell shown as empty.
     */
    public record Value(String fieldKey, String value, boolean matched) {
    }

    /**
     * A joined row of the report table: the message a reader recognises plus the completeness of its answer.
     */
    public record RowView(long messageId, Instant receivedAt, String subject, String fromAddr, boolean complete,
                          Instant extractedAt, String sortValue) {
    }

    public record ValueRow(long messageId, String fieldKey, String value, boolean matched) {
    }

    /**
     * The counters of the report list: how many rows the template has, how many of them are missing a
     * required column, and when it last wrote anything.
     */
    public record Stat(long reportId, long total, long incomplete, Instant lastAt) {

        public static Stat empty() {
            return new Stat(0L, 0L, 0L, null);
        }
    }
}
