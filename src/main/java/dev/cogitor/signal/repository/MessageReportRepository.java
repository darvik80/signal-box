package dev.cogitor.signal.repository;

import dev.cogitor.signal.domain.MailMessage;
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
 * The answers a report got from the archive: one header row per answer a message gives - which is one per row
 * of a template that splits a digest - and one row per column that was asked about it. Statements live in the
 * XML file of the same name.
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
     *
     * <p>A report that splits writes as many header rows as the message answered, and a digest that grew
     * shorter since the last run would otherwise keep the rows it no longer has: the highest row kept is
     * therefore cut off from above before the new answers are written.
     */
    default void persist(long messageId, List<Extraction> extractions) {
        // The guard of the two delete statements reads the list itself, and an image can only evaluate what it
        // was told about: a call of size() on a JDK list is reflective. Absence says the same thing as an empty
        // list, so the decision is made here and the statement is handed one or the other.
        List<Long> kept = extractions.isEmpty() ? null
                : extractions.stream().map(Extraction::reportId).toList();
        dropOther(messageId, kept);
        dropOtherValues(messageId, kept);
        Map<Long, Integer> highest = new LinkedHashMap<>();
        for (Extraction extraction : extractions) {
            highest.merge(extraction.reportId(), extraction.rowNo(), Math::max);
        }
        highest.forEach((reportId, rowNo) -> {
            dropRowsAbove(messageId, reportId, rowNo);
            dropRowValuesAbove(messageId, reportId, rowNo);
        });
        saveAll(extractions);
    }

    /**
     * Stores one answer set, overwriting whatever this row of this message had for this report. Idempotent, so
     * reprocessing a message is safe the same way a folder link is.
     */
    default void replace(Extraction extraction) {
        int rowNo = extraction.rowNo();
        putHeader(extraction.messageId(), extraction.reportId(), rowNo, extraction.complete(), Instant.now(),
                extraction.jobExecutionId());
        clearValues(extraction.messageId(), extraction.reportId(), rowNo);
        List<Value> values = extraction.values();
        for (int i = 0; i < values.size(); i++) {
            addValue(extraction.messageId(), extraction.reportId(), rowNo, values.get(i), i);
        }
    }

    void putHeader(@Param("messageId") long messageId, @Param("reportId") long reportId,
                   @Param("rowNo") int rowNo, @Param("complete") boolean complete, @Param("now") Instant now,
                   @Param("executionId") long jobExecutionId);

    // Both take an absent list rather than an empty one: the guard of the delete can only read presence.
    void dropOther(@Param("messageId") long messageId, @Param("keep") List<Long> keptReportIds);

    void dropOtherValues(@Param("messageId") long messageId, @Param("keep") List<Long> keptReportIds);

    void dropRowsAbove(@Param("messageId") long messageId, @Param("reportId") long reportId,
                       @Param("keepThrough") int rowNo);

    void dropRowValuesAbove(@Param("messageId") long messageId, @Param("reportId") long reportId,
                            @Param("keepThrough") int rowNo);

    void clearValues(@Param("messageId") long messageId, @Param("reportId") long reportId,
                     @Param("rowNo") int rowNo);

    void addValue(@Param("messageId") long messageId, @Param("reportId") long reportId,
                  @Param("rowNo") int rowNo, @Param("v") Value value, @Param("position") int position);

    default Map<RowKey, List<Value>> valuesFor(long reportId, Collection<Long> messageIds) {
        Map<RowKey, List<Value>> byRow = new LinkedHashMap<>();
        if (messageIds.isEmpty()) {
            return byRow;
        }
        for (ValueRow row : selectValues(reportId, messageIds)) {
            byRow.computeIfAbsent(row.key(), key -> new ArrayList<>())
                    .add(new Value(row.fieldKey(), row.value(), row.matched()));
        }
        return byRow;
    }

    /**
     * One page of the report table. {@code sortFieldKey} names a column of the template and may be
     * {@code null}, in which case rows arrive newest first; an unknown key simply sorts on nothing.
     *
     * <p>{@code showClosed} is the escape hatch of a rule worth stating twice, here and in
     * {@link #countRows(long, String, Instant, Instant, boolean, boolean)}: a report is the list of what a
     * message still owes the reader, so the answers of a letter they marked {@code DONE} or {@code ARCHIVED}
     * stay stored but leave the table - the operator closed the letter, not the row.
     */
    default List<RowView> rows(long reportId, String needle, Instant since, Instant until,
                               boolean onlyIncomplete, boolean showClosed, String sortFieldKey,
                               boolean descending, int limit, int offset) {
        return selectRows(reportId, needle(needle), since, until, onlyIncomplete, showClosed, sortFieldKey,
                descending, limit, offset);
    }

    default long countRows(long reportId, String needle, Instant since, Instant until, boolean onlyIncomplete,
                           boolean showClosed) {
        return countMatching(reportId, needle(needle), since, until, onlyIncomplete, showClosed);
    }

    List<RowView> selectRows(@Param("reportId") long reportId, @Param("needle") String needle,
                             @Param("since") Instant since, @Param("until") Instant until,
                             @Param("onlyIncomplete") boolean onlyIncomplete,
                             @Param("showClosed") boolean showClosed,
                             @Param("sortFieldKey") String sortFieldKey,
                             @Param("descending") boolean descending,
                             @Param("limit") int limit, @Param("offset") int offset);

    long countMatching(@Param("reportId") long reportId, @Param("needle") String needle,
                       @Param("since") Instant since, @Param("until") Instant until,
                       @Param("onlyIncomplete") boolean onlyIncomplete,
                       @Param("showClosed") boolean showClosed);

    List<ValueRow> selectValues(@Param("reportId") long reportId, @Param("ids") Collection<Long> messageIds);

    /**
     * The messages that already belong to the report, newest first and capped, which is the snapshot a
     * re-extract queues. A message of a splitting report has several answer rows, so these are named once.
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
     * One message answered by one template, as the pipeline hands it to the writer. {@code rowNo} numbers the
     * answers of a template that splits its message, and is {@code 0} for every report that reads one message
     * as one row.
     */
    public record Extraction(long messageId, long reportId, long jobExecutionId, int rowNo, boolean complete,
                             List<Value> values) {
    }

    /**
     * One column of that answer. {@code matched} is false when the pattern simply did not hit, which is what
     * lets a template be reported as outdated instead of a cell shown as empty.
     */
    public record Value(String fieldKey, String value, boolean matched) {
    }

    /**
     * A joined row of the report table: the message a reader recognises, the answer of one row of it, the
     * completeness of that answer - and the review status of the letter, which is what a report of closed mail
     * explains itself with.
     */
    public record RowView(long messageId, int rowNo, Instant receivedAt, String subject, String fromAddr,
                          MailMessage.ReviewStatus reviewStatus, boolean complete, Instant extractedAt,
                          String sortValue) {

        public RowKey key() {
            return new RowKey(messageId, rowNo);
        }

        /** Whether the operator is done with the letter this row was read out of. */
        public boolean closed() {
            return reviewStatus == MailMessage.ReviewStatus.DONE
                    || reviewStatus == MailMessage.ReviewStatus.ARCHIVED;
        }
    }

    public record ValueRow(long messageId, int rowNo, String fieldKey, String value, boolean matched) {

        public RowKey key() {
            return new RowKey(messageId, rowNo);
        }
    }

    /**
     * The line a message answers in one report. A report that does not split its messages has one of these per
     * message, and the number is always {@code 0}.
     */
    public record RowKey(long messageId, int rowNo) {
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
