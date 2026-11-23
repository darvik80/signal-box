package dev.cogitor.signal.repository;

import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.RuleRevision;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;

/**
 * Append-only history of rule edits. Statements live in the XML file of the same name.
 *
 * <p>Revisions outlive the rule they describe: {@code rule_id} carries no foreign key on purpose, so deleting
 * a rule keeps the explanation of the folder assignments it made.
 */
@Mapper
public interface RuleRevisionRepository {

    /**
     * Number of history rows the rule page shows, newest first.
     */
    int HISTORY_SIZE = 30;

    default void record(MailRule rule, RuleRevision.Action action) {
        insert(new RuleRevision(null, rule.id(), action, rule.name(), rule.matchMode(), rule.priority(),
                rule.targetFolderId(), rule.enabled(), rule.stopOnMatch(), rule.reviewStatus(),
                rule.definition(), Instant.now()));
    }

    void insert(@Param("r") RuleRevision revision);

    List<RuleRevision> findByRuleId(@Param("ruleId") long ruleId, @Param("limit") int limit);
}
