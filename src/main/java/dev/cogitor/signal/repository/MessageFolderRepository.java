package dev.cogitor.signal.repository;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Many-to-many assignments between messages and virtual folders. Statements live in
 * {@code mybatis/MessageFolderRepository.xml}.
 */
@Mapper
public interface MessageFolderRepository {

    default void assign(long messageId, long folderId, String source, double confidence, String reason) {
        insertLink(messageId, folderId, source, confidence, reason, Instant.now());
    }

    void insertLink(@Param("messageId") long messageId, @Param("folderId") long folderId,
                    @Param("source") String source, @Param("confidence") double confidence,
                    @Param("reason") String reason, @Param("now") Instant now);

    default void assignAll(Collection<Assignment> assignments) {
        for (Assignment assignment : assignments) {
            assign(assignment.messageId(), assignment.folderId(), assignment.source(),
                    assignment.confidence(), assignment.reason());
        }
    }

    void remove(@Param("messageId") long messageId, @Param("folderId") long folderId);

    List<FolderLink> findByMessage(@Param("messageId") long messageId);

    default Map<Long, List<FolderLink>> findForMessages(Collection<Long> messageIds) {
        Map<Long, List<FolderLink>> result = new LinkedHashMap<>();
        if (messageIds.isEmpty()) {
            return result;
        }
        for (MessageFolderRow row : selectForMessages(messageIds)) {
            result.computeIfAbsent(row.messageId(), key -> new ArrayList<>()).add(row.link());
        }
        return result;
    }

    List<MessageFolderRow> selectForMessages(@Param("ids") Collection<Long> messageIds);

    /**
     * One joined row of the batch lookup; {@link #link()} projects the folder side of it.
     */
    public record MessageFolderRow(long messageId, long folderId, String code, String name, String source,
                                   String reason) {

        public FolderLink link() {
            return new FolderLink(folderId, code, name, source, reason);
        }
    }

    public record FolderLink(long folderId, String code, String name, String source, String reason) {
    }

    public record Assignment(long messageId, long folderId, String source, double confidence, String reason) {
    }
}
