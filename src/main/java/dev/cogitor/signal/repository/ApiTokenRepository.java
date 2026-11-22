package dev.cogitor.signal.repository;

import dev.cogitor.signal.domain.ApiToken;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Bearer tokens of the MCP endpoint. Statements live in {@code mybatis/ApiTokenRepository.xml}; the secret
 * itself is never stored, only its SHA-256 fingerprint, which is what {@link #findByHash} looks up.
 */
@Mapper
public interface ApiTokenRepository {

    List<ApiToken> findAll();

    Optional<ApiToken> findById(@Param("id") long id);

    Optional<ApiToken> findByName(@Param("name") String name);

    Optional<ApiToken> findByHash(@Param("tokenHash") String tokenHash);

    long insert(ApiToken token);

    void update(@Param("t") ApiToken token);

    void delete(@Param("id") long id);

    void markUsed(@Param("id") long id, @Param("usedAt") Instant usedAt);
}
