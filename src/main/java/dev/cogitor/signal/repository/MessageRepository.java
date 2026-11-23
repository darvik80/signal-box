package dev.cogitor.signal.repository;

import dev.cogitor.signal.domain.MailMessage;
import lombok.Builder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Metadata of ingested messages. Statements live in the XML file of the same name.
 *
 * <p>Methods whose SQL needs a wall-clock stamp, or whose result shape is a Java aggregate rather than a
 * row, are {@code default} wrappers over a scalar-parameter statement. That keeps {@code Instant.now()}
 * and the LIKE normalisation in Java, where they are testable, and every SQL fragment in the mapper file.
 */
@Mapper
public interface MessageRepository {

    default long insert(NewMessage message) {
        return insertAt(message, Instant.now());
    }

    long insertAt(@Param("m") NewMessage message, @Param("now") Instant now);

    boolean dedupeExists(@Param("accountId") long accountId, @Param("key") String dedupeKey);

    Optional<MailMessage> findById(@Param("id") long id);

    default List<MailMessage> findPage(MessageFilter filter, int limit, int offset) {
        return selectPage(filter.accountId(), filter.folderId(), filter.state(), filter.reviewStatus(),
                needle(filter.sender()), needle(filter.subject()), filter.since(), filter.until(), limit, offset);
    }

    default long count(MessageFilter filter) {
        return countMatching(filter.accountId(), filter.folderId(), filter.state(), filter.reviewStatus(),
                needle(filter.sender()), needle(filter.subject()), filter.since(), filter.until());
    }

    /**
     * Ids of the newest messages matching the browser filter, capped by {@code limit} so a bulk action
     * on an unfiltered list cannot queue the whole archive at once.
     */
    default List<Long> findIdsMatching(MessageFilter filter, int limit) {
        return selectIdsMatching(filter.accountId(), filter.folderId(), filter.state(), filter.reviewStatus(),
                needle(filter.sender()), needle(filter.subject()), filter.since(), filter.until(), limit);
    }

    List<MailMessage> selectPage(@Param("accountId") Long accountId, @Param("folderId") Long folderId,
                                 @Param("state") MailMessage.State state,
                                 @Param("reviewStatus") MailMessage.ReviewStatus reviewStatus,
                                 @Param("senderNeedle") String senderNeedle,
                                 @Param("subjectNeedle") String subjectNeedle,
                                 @Param("since") Instant since, @Param("until") Instant until,
                                 @Param("limit") int limit, @Param("offset") int offset);

    long countMatching(@Param("accountId") Long accountId, @Param("folderId") Long folderId,
                       @Param("state") MailMessage.State state,
                       @Param("reviewStatus") MailMessage.ReviewStatus reviewStatus,
                       @Param("senderNeedle") String senderNeedle,
                       @Param("subjectNeedle") String subjectNeedle,
                       @Param("since") Instant since, @Param("until") Instant until);

    List<Long> selectIdsMatching(@Param("accountId") Long accountId, @Param("folderId") Long folderId,
                                 @Param("state") MailMessage.State state,
                                 @Param("reviewStatus") MailMessage.ReviewStatus reviewStatus,
                                 @Param("senderNeedle") String senderNeedle,
                                 @Param("subjectNeedle") String subjectNeedle,
                                 @Param("since") Instant since, @Param("until") Instant until,
                                 @Param("limit") int limit);

    default List<MailMessage> findReceivedAfter(long afterId, int limit) {
        return selectReceivedAfter(null, afterId, limit);
    }

    default List<MailMessage> findReceivedAfter(Long accountId, long afterId, int limit) {
        return selectReceivedAfter(accountId, afterId, limit);
    }

    List<MailMessage> selectReceivedAfter(@Param("accountId") Long accountId, @Param("afterId") long afterId,
                                          @Param("limit") int limit);

    long countByState(@Param("state") MailMessage.State state);

    default Map<MailMessage.State, Long> countGroupedByState() {
        Map<MailMessage.State, Long> result = new HashMap<>();
        for (StateCount row : selectStateCounts()) {
            result.put(row.state(), row.total());
        }
        return result;
    }

    default Map<MailMessage.ReviewStatus, Long> countGroupedByReviewStatus() {
        Map<MailMessage.ReviewStatus, Long> result = new HashMap<>();
        for (ReviewStatusCount row : selectReviewStatusCounts()) {
            result.put(row.reviewStatus(), row.total());
        }
        return result;
    }

    List<StateCount> selectStateCounts();

    List<ReviewStatusCount> selectReviewStatusCounts();

    default void markProcessed(long id, long jobExecutionId, String summary) {
        applyProcessed(id, jobExecutionId, summary, Instant.now());
    }

    void applyProcessed(@Param("id") long id, @Param("executionId") long jobExecutionId,
                        @Param("summary") String summary, @Param("now") Instant now);

    default void markFailed(long id, String error) {
        applyFailed(id, error, Instant.now());
    }

    void applyFailed(@Param("id") long id, @Param("error") String error, @Param("now") Instant now);

    default void updateReviewStatus(Collection<Long> ids, MailMessage.ReviewStatus status) {
        if (!ids.isEmpty()) {
            applyReviewStatus(ids, status, Instant.now());
        }
    }

    void applyReviewStatus(@Param("ids") Collection<Long> ids, @Param("status") MailMessage.ReviewStatus status,
                           @Param("now") Instant now);

    /**
     * The triage a rule decided on while it filed the message. The statement writes only while the message is
     * still {@code NEW}, so reprocessing a message a person has already put in a pile of their own cannot move it
     * back out of it.
     */
    void applyRuleReviewStatus(@Param("id") long id, @Param("status") MailMessage.ReviewStatus status,
                               @Param("now") Instant now);

    default void scheduleReprocess(Collection<Long> ids) {
        if (!ids.isEmpty()) {
            applyReprocess(ids, Instant.now());
        }
    }

    void applyReprocess(@Param("ids") Collection<Long> ids, @Param("now") Instant now);

    List<String> allEmlPaths();

    List<Long> findIdsMissingEml();

    /**
     * Search operand for the {@code LIKE} patterns of the browser; the wildcards are added in SQL.
     */
    private static String needle(String value) {
        return value == null || value.isBlank() ? null : value.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Everything needed to persist an ingested message; folders are assigned later by the job.
     * Most callers know only part of the envelope (POP3 has no uid, an unparsable message no subject),
     * so instances are built through {@link #builder()} to keep the unset optional columns explicit.
     */
    @Builder
    public record NewMessage(long accountId, String mailbox, Long uidValidity, Long imapUid, String rfcMessageId,
                             String dedupeKey, String subject, String fromAddr, String fromName, String toAddrs,
                             String ccAddrs, Instant sentAt, Instant receivedAt, long sizeBytes,
                             int attachmentCount, String emlPath) {
    }

    public record StateCount(MailMessage.State state, long total) {
    }

    public record ReviewStatusCount(MailMessage.ReviewStatus reviewStatus, long total) {
    }
}
