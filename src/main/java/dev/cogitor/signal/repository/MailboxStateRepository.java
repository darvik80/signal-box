package dev.cogitor.signal.repository;

import dev.cogitor.signal.domain.MailboxState;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Incremental fetch markers per account folder. Statements live in {@code mybatis/MailboxStateRepository.xml}.
 */
@Mapper
public interface MailboxStateRepository {

    Optional<MailboxState> find(@Param("accountId") long accountId, @Param("mailbox") String mailbox);

    List<MailboxState> findByAccount(@Param("accountId") long accountId);

    /**
     * Keeps the previous {@code last_uid} when the caller passes {@code null} (POP3 has no uid).
     */
    void upsert(@Param("accountId") long accountId, @Param("mailbox") String mailbox,
                @Param("uidValidity") Long uidValidity, @Param("lastUid") Long lastUid,
                @Param("polledAt") Instant polledAt);
}
