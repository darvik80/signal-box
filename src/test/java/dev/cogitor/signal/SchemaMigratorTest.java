package dev.cogitor.signal;

import dev.cogitor.signal.config.SchemaMigrator;
import dev.cogitor.signal.domain.MailAccount;
import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.ReportDefinition;
import dev.cogitor.signal.repository.AccountRepository;
import dev.cogitor.signal.repository.MessageReportRepository;
import dev.cogitor.signal.repository.MessageReportRepository.Extraction;
import dev.cogitor.signal.repository.MessageReportRepository.RowKey;
import dev.cogitor.signal.repository.MessageReportRepository.Value;
import dev.cogitor.signal.repository.MessageRepository;
import dev.cogitor.signal.repository.MigrationRepository;
import dev.cogitor.signal.repository.ReportRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * The upgrade of a database that was written before a report could answer one message several times.
 *
 * <p>{@code db/schema.sql} only ever creates what is missing, so an installed database keeps the shape of the
 * release that created it, and a column or a primary key changed in that file reaches it through
 * {@link SchemaMigrator} alone. This test therefore rebuilds the older shape - the tables of the answers
 * without a row number, the template without the two columns of a list - and checks that the migrator both
 * upgrades it and leaves the mappers able to work on the result. Nothing but running the statements proves
 * that a migration and a schema file agree.
 */
@Transactional
@SpringBootTest
class SchemaMigratorTest {

    private static final Path WORK = TestEnvironment.workDir("migrator");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestEnvironment.configure(registry, WORK);
    }

    /**
     * The two answer tables as the release before the split shipped them, the template with the columns of a list
     * taken back out of it, and both rule tables from before a match could name a triage.
     */
    private static final List<String> OLD_SHAPE = List.of(
            "DROP TABLE message_report_value",
            "DROP TABLE message_report",
            "ALTER TABLE report_definition DROP COLUMN row_pattern",
            "ALTER TABLE report_definition DROP COLUMN link_base",
            "ALTER TABLE mail_rule DROP COLUMN review_status",
            "ALTER TABLE mail_rule_revision DROP COLUMN review_status",
            """
            CREATE TABLE message_report (
                message_id       INTEGER NOT NULL REFERENCES mail_message (id) ON DELETE CASCADE,
                report_id        INTEGER NOT NULL REFERENCES report_definition (id) ON DELETE CASCADE,
                complete         INTEGER NOT NULL DEFAULT 1,
                extracted_at     TEXT    NOT NULL,
                job_execution_id INTEGER,
                PRIMARY KEY (message_id, report_id)
            )""",
            """
            CREATE TABLE message_report_value (
                message_id INTEGER NOT NULL REFERENCES mail_message (id) ON DELETE CASCADE,
                report_id  INTEGER NOT NULL REFERENCES report_definition (id) ON DELETE CASCADE,
                field_key  TEXT    NOT NULL,
                value      TEXT,
                matched    INTEGER NOT NULL DEFAULT 0,
                position   INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (message_id, report_id, field_key)
            )""");

    @Autowired
    private DataSource source;
    @Autowired
    private MigrationRepository schema;
    @Autowired
    private SchemaMigrator migrator;
    @Autowired
    private ReportRepository reports;
    @Autowired
    private MessageReportRepository answers;
    @Autowired
    private MessageRepository messages;
    @Autowired
    private AccountRepository accounts;

    private Instant base;
    private long accountId;
    private long messageId;
    private long reportId;

    @BeforeEach
    void writeAnAnswerIntoTheOldShape() throws SQLException {
        base = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        accountId = accounts.insert(account());
        messageId = messages.insert(MessageRepository.NewMessage.builder()
                .accountId(accountId)
                .mailbox("INBOX")
                .dedupeKey("migrated-1")
                .subject("Freelancer digest for you")
                .fromAddr("notify@freelancer.example")
                .receivedAt(base)
                .sizeBytes(2048)
                .attachmentCount(0)
                .emlPath("m/migrated-1.eml")
                .build());
        reportId = reports.insert(ReportDefinition.builder()
                .code("migrated-report")
                .name("Migrated report")
                .enabled(true)
                .priority(100)
                .matchMode(MailRule.MatchMode.ALL)
                .linkField("apply")
                .linkBase("https://www.freelancer.com")
                .rowPattern("[^\\n]+\\nBudget: \\$\\d+ - \\$\\d{3,}")
                .conditions(List.of())
                .fields(List.of())
                .createdAt(base)
                .updatedAt(base)
                .build());
        downgrade();
        execute("INSERT INTO message_report (message_id, report_id, complete, extracted_at) VALUES ("
                + messageId + ", " + reportId + ", 1, '2026-01-01T00:00:00Z')");
        execute("INSERT INTO message_report_value (message_id, report_id, field_key, value, matched, position)"
                + " VALUES (" + messageId + ", " + reportId + ", 'title', 'An answer of the old run', 1, 0)");
    }

    @Test
    void anInstalledDatabaseGainsTheRowNumbersAndKeepsItsTemplates() {
        assertThat(schema.columns("report_definition")).doesNotContain("row_pattern", "link_base");
        assertThat(schema.columns("message_report")).doesNotContain("row_no");
        assertThat(schema.columns("mail_rule")).doesNotContain("review_status");
        assertThat(schema.columns("mail_rule_revision")).doesNotContain("review_status");
        assertThat(answers.countRows(reportId, null, null, null, false, false)).isEqualTo(1);

        migrator.afterPropertiesSet();

        assertThat(schema.columns("report_definition")).contains("row_pattern", "link_base");
        assertThat(schema.columns("mail_rule")).contains("review_status");
        assertThat(schema.columns("mail_rule_revision")).contains("review_status");
        assertThat(schema.columns("message_report")).contains("row_no");
        assertThat(schema.columns("message_report_value")).contains("row_no");
        // the template of the older release is what survives the upgrade: a column taken away by the downgrade
        // took its value with it, so the two columns of a list come back empty until the operator fills them in
        ReportDefinition kept = reports.findById(reportId).orElseThrow();
        assertThat(answers.countRows(reportId, null, null, null, false, false)).isZero();
        assertThat(answers.valuesFor(reportId, List.of(messageId))).isEmpty();
        assertThat(kept.code()).isEqualTo("migrated-report");
        assertThat(kept.linkField()).isEqualTo("apply");
        assertThat(kept.linkBase()).isNull();
        assertThat(kept.splits()).isFalse();

        // which is exactly what the upgraded columns are then able to carry
        reports.update(kept.toBuilder()
                .linkBase("https://www.freelancer.com")
                .rowPattern("[^\\n]+\\nBudget: \\$\\d+ - \\$\\d{3,}")
                .build());
        ReportDefinition edited = reports.findById(reportId).orElseThrow();
        assertThat(edited.linkBase()).isEqualTo("https://www.freelancer.com");
        assertThat(edited.splits()).isTrue();
        assertThat(edited.link("/projects/web-design/vacancy.html"))
                .isEqualTo("https://www.freelancer.com/projects/web-design/vacancy.html");

        // and the writer of the pipeline speaks the upgraded shape, two rows of one message included
        answers.persist(messageId, List.of(
                row(0, "WordPress site for a bakery"),
                row(1, "Fleet dashboard")));
        assertThat(answers.rows(reportId, null, null, null, false, false, null, false, 10, 0))
                .extracting(MessageReportRepository.RowView::rowNo)
                .containsExactly(0, 1);
        assertThat(answers.valuesFor(reportId, List.of(messageId)))
                .containsKeys(new RowKey(messageId, 0), new RowKey(messageId, 1));

        // the steps look at the shape of the live tables, so a finished upgrade repeats as nothing
        assertThatCode(migrator::afterPropertiesSet).doesNotThrowAnyException();
        assertThat(schema.columns("report_definition")).contains("row_pattern");
    }

    private Extraction row(int rowNo, String title) {
        return new Extraction(messageId, reportId, 7L, rowNo, true,
                List.of(new Value("title", title, true)));
    }

    private void downgrade() throws SQLException {
        for (String statement : OLD_SHAPE) {
            execute(statement);
        }
    }

    /**
     * Straight DDL, which no mapper of the application would own: this is the shape an older release left
     * behind, not something the running system ever asks for.
     */
    private void execute(String statement) throws SQLException {
        var connection = DataSourceUtils.getConnection(source);
        try (Statement sql = connection.createStatement()) {
            sql.execute(statement);
        } finally {
            DataSourceUtils.releaseConnection(connection, source);
        }
    }

    private MailAccount account() {
        return MailAccount.builder()
                .name("migrated")
                .protocol(MailAccount.Protocol.IMAP)
                .host("localhost")
                .port(1143)
                .username("user")
                .secretCipher("cipher-text")
                .security(MailAccount.SecurityMode.SSL)
                .authType("PASSWORD")
                .mailboxList("INBOX")
                .extraProps("{}")
                .pollIntervalSec(300)
                .readBatchSize(50)
                .postAction(MailAccount.PostAction.KEEP)
                .enabled(true)
                .createdAt(base)
                .updatedAt(base)
                .version(0)
                .build();
    }
}
