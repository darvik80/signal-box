package dev.cogitor.signal.repository;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Per-detector settings edited from the UI: order, on/off switch, default folder and JSON params.
 * Statements live in {@code mybatis/ProcessorConfigRepository.xml}.
 */
@Mapper
public interface ProcessorConfigRepository {

    List<ProcessorConfig> findAll();

    Optional<ProcessorConfig> findByKey(@Param("key") String key);

    default void insert(String key, int priority, String paramsJson) {
        insertRow(key, priority, paramsJson, Instant.now());
    }

    void insertRow(@Param("key") String key,
                   @Param("priority") int priority, @Param("params") String paramsJson,
                   @Param("now") Instant now);

    default void update(String key, boolean enabled, int priority, Long targetFolderId, boolean stopOnMatch,
                        String paramsJson) {
        updateRow(key, enabled, priority, targetFolderId, stopOnMatch, paramsJson, Instant.now());
    }

    void updateRow(@Param("key") String key, @Param("enabled") boolean enabled, @Param("priority") int priority,
                   @Param("targetFolderId") Long targetFolderId, @Param("stopOnMatch") boolean stopOnMatch,
                   @Param("params") String paramsJson, @Param("now") Instant now);

    public record ProcessorConfig(long id, String key, boolean enabled, int priority,
                                  Long targetFolderId, boolean stopOnMatch, String paramsJson, Instant updatedAt) {
    }
}
