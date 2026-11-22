package dev.cogitor.signal.repository;

import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.ReportDefinition;
import dev.cogitor.signal.domain.ReportField;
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
 * Report templates: a header row, its predicates and its columns. Statements live in
 * {@code mybatis/ReportRepository.xml}.
 *
 * <p>Predicates are the same {@link RuleCondition} records the Rules page edits, which is what lets a report
 * scope itself to a message set with the language folders are built in and share one evaluator. Read that way
 * {@link RuleCondition#ruleId()} carries the owning report id; the mapper aliases the column, and nothing
 * downstream reads the field.
 *
 * <p>As with rules, SQL returns the header row ({@link ReportProjection}) and the two child sets are loaded
 * once for the whole result and attached here in Java.
 */
@Mapper
public interface ReportRepository {

    default List<ReportDefinition> findAll() {
        return withParts(selectAll());
    }

    default List<ReportDefinition> findEnabled() {
        return withParts(selectEnabled());
    }

    default Optional<ReportDefinition> findById(long id) {
        return selectById(id).map(projection -> assemble(projection,
                conditionsByReport().get(projection.id()), fieldsByReport().get(projection.id())));
    }

    /**
     * The template addressed by its code, which is how a machine caller and the CSV file name refer to a
     * report without knowing the id a fresh database gave it.
     */
    default Optional<ReportDefinition> findByCode(String code) {
        return selectByCode(code).map(projection -> assemble(projection,
                conditionsByReport().get(projection.id()), fieldsByReport().get(projection.id())));
    }

    /**
     * Whether the code is already used by another report, which is what makes it addressable from the MCP
     * tools and the CSV file name.
     */
    default boolean codeTaken(String code, Long excludedId) {
        return selectByCode(code)
                .filter(projection -> excludedId == null || projection.id() != excludedId.longValue())
                .isPresent();
    }

    List<ReportProjection> selectAll();

    List<ReportProjection> selectEnabled();

    Optional<ReportProjection> selectById(@Param("id") long id);

    Optional<ReportProjection> selectByCode(@Param("code") String code);

    List<RuleCondition> selectAllConditions();

    List<ReportField> selectAllFields();

    default long insert(ReportDefinition report) {
        long id = insertReport(report);
        replaceChildren(id, report);
        return id;
    }

    default void update(ReportDefinition report) {
        updateReport(report, Instant.now());
        replaceChildren(report.id(), report);
    }

    long insertReport(ReportDefinition report);

    void updateReport(@Param("r") ReportDefinition report, @Param("now") Instant now);

    void delete(@Param("id") long id);

    /**
     * Children are replaced rather than merged, so removing a column from the template removes its rows too.
     * The editor order is stored as the position of every predicate and column.
     */
    default void replaceChildren(long reportId, ReportDefinition report) {
        deleteConditions(reportId);
        deleteFields(reportId);
        List<RuleCondition> conditions = report.conditions();
        if (conditions != null) {
            for (int i = 0; i < conditions.size(); i++) {
                insertCondition(reportId, conditions.get(i), i);
            }
        }
        List<ReportField> fields = report.fields();
        if (fields != null) {
            for (int i = 0; i < fields.size(); i++) {
                insertField(reportId, fields.get(i), i);
            }
        }
    }

    void deleteConditions(@Param("reportId") long reportId);

    void insertCondition(@Param("reportId") long reportId, @Param("c") RuleCondition condition,
                         @Param("position") int position);

    void deleteFields(@Param("reportId") long reportId);

    void insertField(@Param("reportId") long reportId, @Param("f") ReportField field,
                     @Param("position") int position);

    default Map<Long, List<RuleCondition>> conditionsByReport() {
        Map<Long, List<RuleCondition>> byReport = new LinkedHashMap<>();
        for (RuleCondition condition : selectAllConditions()) {
            byReport.computeIfAbsent(condition.ruleId(), key -> new ArrayList<>()).add(condition);
        }
        return byReport;
    }

    default Map<Long, List<ReportField>> fieldsByReport() {
        Map<Long, List<ReportField>> byReport = new LinkedHashMap<>();
        for (ReportField field : selectAllFields()) {
            byReport.computeIfAbsent(field.reportId(), key -> new ArrayList<>()).add(field);
        }
        return byReport;
    }

    default List<ReportDefinition> withParts(List<ReportProjection> projections) {
        Map<Long, List<RuleCondition>> conditions = conditionsByReport();
        Map<Long, List<ReportField>> fields = fieldsByReport();
        return projections.stream()
                .map(projection -> assemble(projection, conditions.get(projection.id()), fields.get(projection.id())))
                .toList();
    }

    static ReportDefinition assemble(ReportProjection projection, List<RuleCondition> conditions,
                                     List<ReportField> fields) {
        return ReportDefinition.builder()
                .id(projection.id())
                .code(projection.code())
                .name(projection.name())
                .enabled(projection.enabled())
                .priority(projection.priority())
                .matchMode(projection.matchMode())
                .linkField(projection.linkField())
                .linkBase(projection.linkBase())
                .rowPattern(projection.rowPattern())
                .conditions(conditions == null ? List.of() : List.copyOf(conditions))
                .fields(fields == null ? List.of() : List.copyOf(fields))
                .createdAt(projection.createdAt())
                .updatedAt(projection.updatedAt())
                .build();
    }

    public record ReportProjection(long id, String code, String name, boolean enabled, int priority,
                                   MailRule.MatchMode matchMode, String linkField, String linkBase,
                                   String rowPattern, Instant createdAt, Instant updatedAt) {
    }
}
