package dev.cogitor.signal.repository;

import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.RuleCondition;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Rules edited from the UI, stored as a header row plus ordered predicates. Statements live in the XML file of the
 * same name.
 *
 * <p>SQL returns the header row ({@link RuleProjection}) because {@link MailRule} also carries its
 * conditions, which are loaded once for the whole result set and attached here in Java.
 */
@Mapper
public interface RuleRepository {

    default List<MailRule> findAll() {
        return withConditions(selectAll());
    }

    default List<MailRule> findEnabled() {
        return withConditions(selectEnabled());
    }

    default Optional<MailRule> findById(long id) {
        return selectById(id).map(projection -> assemble(projection, conditionsByRule().get(projection.id())));
    }

    List<RuleProjection> selectAll();

    List<RuleProjection> selectEnabled();

    Optional<RuleProjection> selectById(@Param("id") long id);

    List<RuleCondition> selectAllConditions();

    default long insert(MailRule rule) {
        long id = insertRule(rule);
        replaceConditions(id, rule.conditions());
        return id;
    }

    default void update(MailRule rule) {
        updateRule(rule, Instant.now());
        replaceConditions(rule.id(), rule.conditions());
    }

    long insertRule(MailRule rule);

    void updateRule(@Param("r") MailRule rule, @Param("now") Instant now);

    void delete(@Param("id") long id);

    default void replaceConditions(long ruleId, List<RuleCondition> conditions) {
        deleteConditions(ruleId);
        if (conditions == null) {
            return;
        }
        for (int i = 0; i < conditions.size(); i++) {
            insertCondition(ruleId, conditions.get(i), i);
        }
    }

    void deleteConditions(@Param("ruleId") long ruleId);

    void insertCondition(@Param("ruleId") long ruleId, @Param("c") RuleCondition condition,
                         @Param("position") int position);

    default Map<Long, List<RuleCondition>> conditionsByRule() {
        Map<Long, List<RuleCondition>> byRule = new LinkedHashMap<>();
        for (RuleCondition condition : selectAllConditions()) {
            byRule.computeIfAbsent(condition.ruleId(), key -> new ArrayList<>()).add(condition);
        }
        return byRule;
    }

    default List<MailRule> withConditions(List<RuleProjection> projections) {
        Map<Long, List<RuleCondition>> byRule = conditionsByRule();
        return projections.stream()
                .map(projection -> assemble(projection, byRule.get(projection.id())))
                .toList();
    }

    static MailRule assemble(RuleProjection projection, List<RuleCondition> conditions) {
        return MailRule.builder()
                .id(projection.id())
                .name(projection.name())
                .enabled(projection.enabled())
                .priority(projection.priority())
                .matchMode(projection.matchMode())
                .targetFolderId(projection.targetFolderId())
                .stopOnMatch(projection.stopOnMatch())
                .reviewStatus(projection.reviewStatus())
                .conditions(conditions == null ? List.of() : List.copyOf(conditions))
                .createdAt(projection.createdAt())
                .updatedAt(projection.updatedAt())
                .build();
    }

    public record RuleProjection(long id, String name, boolean enabled, int priority,
                                 MailRule.MatchMode matchMode, long targetFolderId, boolean stopOnMatch,
                                 MailMessage.ReviewStatus reviewStatus,
                                 Instant createdAt, Instant updatedAt) {
    }
}
