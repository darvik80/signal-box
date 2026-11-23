package dev.cogitor.signal.repository;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

/**
 * Audit trail of every detector/rule evaluation, shown on the message page. Statements live in the XML file of
 * the same name.
 */
@Mapper
public interface ProcessingEventRepository {

    default void addAll(Collection<Event> events) {
        Instant now = Instant.now();
        for (Event event : events) {
            insert(event, now);
        }
    }

    void insert(@Param("e") Event event, @Param("now") Instant now);

    List<EventView> findByMessage(@Param("messageId") long messageId);

    /**
     * How often every stage ran and how often it matched, counted over the newest processed messages. This is
     * the evidence the processors page shows beside each switch: a setting that changes nothing here changes
     * nothing in the mailbox either.
     */
    List<Stat> stats(@Param("limit") int limit);

    public record Event(long messageId, String stage, String refKey, boolean matched, Long targetFolderId,
                        String reason, Long jobExecutionId) {
    }

    public record EventView(String stage, String refKey, boolean matched, String reason, String folderName,
                             Instant createdAt) {
    }

    public record Stat(String refKey, long evaluated, long matched) {
    }
}
