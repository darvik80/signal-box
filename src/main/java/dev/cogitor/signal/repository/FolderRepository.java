package dev.cogitor.signal.repository;

import dev.cogitor.signal.domain.VirtualFolder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Optional;

/**
 * Virtual folders used by the detectors and manual triage. Statements live in
 * {@code mybatis/FolderRepository.xml}; {@code codeTaken} and {@code insert} keep their old Java shape by
 * delegating to a scalar statement, so callers never see the mapping details.
 */
@Mapper
public interface FolderRepository {

    List<VirtualFolder> findAll();

    Optional<VirtualFolder> findById(@Param("id") long id);

    Optional<VirtualFolder> findByCode(@Param("code") String code);

    long countByCode(@Param("code") String code, @Param("excludeId") Long excludeId);

    long insert(VirtualFolder folder);

    void update(@Param("id") long id, @Param("name") String name,
                @Param("description") String description, @Param("sortOrder") int sortOrder);

    /**
     * System folders are protected by both the service layer and the {@code system} flag.
     */
    boolean delete(@Param("id") long id);

    List<FolderCount> countMessages();

    default boolean codeTaken(String code, Long excludeId) {
        return countByCode(code, excludeId) > 0;
    }

    public record FolderCount(long folderId, long total) {
    }
}
