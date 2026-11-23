package dev.cogitor.signal.config;

import dev.cogitor.signal.repository.MigrationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Brings a database written by an earlier {@code db/schema.sql} up to the current shape.
 *
 * <p>The schema file only ever creates tables that do not exist yet, so a column added to it - or a primary key
 * changed in it - never reaches an installed database. Every such column therefore runs through the statements of
 * {@link MigrationRepository} here, guarded by the shape of the live tables rather than by a version number: a
 * fresh install finds the columns already in place and skips every step, and an interrupted upgrade repeats only
 * the step it did not finish.
 *
 * <p>It is a bean whose dependencies are the mappers, so it runs after the schema scripts and before the first
 * scheduled job, request or batch chunk can read an answer table.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SchemaMigrator implements InitializingBean {

    private static final String REPORTS = "report_definition";
    private static final String ANSWERS = "message_report";
    private static final String VALUES = "message_report_value";
    private static final String RULES = "mail_rule";
    private static final String RULE_HISTORY = "mail_rule_revision";

    private final MigrationRepository schema;

    @Override
    public void afterPropertiesSet() {
        List<String> reports = schema.columns(REPORTS);
        if (!reports.contains("row_pattern")) {
            log.info("Adding the row pattern of report templates");
            schema.addReportRowPattern();
        }
        if (!reports.contains("link_base")) {
            log.info("Adding the link base of report templates");
            schema.addReportLinkBase();
        }
        if (!schema.columns(VALUES).contains("row_no")) {
            log.info("Rebuilding the extracted values so one message can answer a report several times");
            schema.dropReportAnswerValues();
            schema.createReportAnswerValues();
            schema.indexReportAnswerValues();
        }
        if (!schema.columns(ANSWERS).contains("row_no")) {
            log.info("Rebuilding the report answers so one message can hold several rows");
            schema.dropReportAnswers();
            schema.createReportAnswers();
            schema.indexReportAnswers();
        }
        List<String> rules = schema.columns(RULES);
        if (!rules.contains("review_status")) {
            log.info("Adding the triage a rule sets when it matches");
            schema.addRuleReviewStatus();
        }
        if (!schema.columns(RULE_HISTORY).contains("review_status")) {
            log.info("Adding the triage to the history of rule edits");
            schema.addRuleRevisionReviewStatus();
        }
    }
}
