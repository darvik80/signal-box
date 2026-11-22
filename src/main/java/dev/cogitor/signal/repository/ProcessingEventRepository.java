package dev.cogitor.signal.repository;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

/**
 * Audit trail of every detector/rule evaluation, shown on the message page. Statements live in
 * {@code mybatis/ProcessingEventRepository.xml}.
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

    public record Event(long messageId, String stage, String refKey, boolean matched, Long targetFolderId,
                        String reason, Long jobExecutionId) {
    }

    public record EventView(String stage, String refKey, boolean matched, String reason, String folderName,
                             Instant createdAt) {
    }
}
