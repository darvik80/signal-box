package dev.cogitor.signal.repository;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * The statements that bring a database written by an earlier schema up to date. Statements live in the XML file of
 * the same name.
 *
 * <p>{@code db/schema.sql} keeps creating the current shape, so what a migration finds is only ever something
 * that is missing. Whether a step still has to run is read from the live table instead of from a version
 * number, which is what makes a step skippable on a fresh install and repeatable after an interrupted one.
 */
@Mapper
public interface MigrationRepository {

    /**
     * The columns a table has now; empty when the table does not exist at all, which is the state an
     * interrupted rebuild leaves behind.
     */
    List<String> columns(@Param("table") String table);

    void addReportRowPattern();

    void addReportLinkBase();

    /**
     * The triage a rule sets when it matches, and its copy in the history of edits: two columns, because a rule
     * that changed last week still has to explain the status a message carries.
     */
    void addRuleReviewStatus();

    void addRuleRevisionReviewStatus();

    /**
     * The two answer tables are dropped and created again because their key changed: SQLite cannot alter a
     * primary key, and the answers are what the extraction produces, so the re-extract button rebuilds them.
     */
    void dropReportAnswers();

    void createReportAnswers();

    void indexReportAnswers();

    void dropReportAnswerValues();

    void createReportAnswerValues();

    void indexReportAnswerValues();
}
