package dev.cogitor.signal.repository;

import dev.cogitor.signal.domain.MailAccount;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Configured mail sources. Statements live in {@code mybatis/AccountRepository.xml}; booleans, enums and
 * the ISO-8601 timestamps of {@link MailAccount} are mapped by MyBatis type handlers instead of manual
 * {@code rs.getXxx} conversion.
 */
@Mapper
public interface AccountRepository {

    List<MailAccount> findAll();

    List<MailAccount> findEnabled();

    Optional<MailAccount> findById(@Param("id") long id);

    Optional<MailAccount> findByName(@Param("name") String name);

    long insert(MailAccount account);

    /**
     * Optimistic update; returns {@code false} when the row was changed concurrently. The row is stamped
     * here rather than taken from the record so a toggle cannot rewrite the previous modification time.
     */
    default boolean update(MailAccount account) {
        return updateAt(account, Instant.now());
    }

    boolean updateAt(@Param("a") MailAccount account, @Param("now") Instant now);

    void delete(@Param("id") long id);

    void markSuccess(@Param("id") long id, @Param("polledAt") Instant polledAt);

    void markFailure(@Param("id") long id, @Param("polledAt") Instant polledAt, @Param("error") String error);
}
