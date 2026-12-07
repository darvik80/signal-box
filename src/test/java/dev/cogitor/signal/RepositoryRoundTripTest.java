package dev.cogitor.signal;

import dev.cogitor.signal.domain.MailAccount;
import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.MailboxState;
import dev.cogitor.signal.domain.ReportDefinition;
import dev.cogitor.signal.domain.ReportField;
import dev.cogitor.signal.domain.RuleCondition;
import dev.cogitor.signal.domain.RuleRevision;
import dev.cogitor.signal.domain.VirtualFolder;
import dev.cogitor.signal.repository.AccountRepository;
import dev.cogitor.signal.repository.FolderRepository;
import dev.cogitor.signal.repository.MailboxStateRepository;
import dev.cogitor.signal.repository.MessageFilter;
import dev.cogitor.signal.repository.MessageFolderRepository;
import dev.cogitor.signal.repository.MessageReportRepository;
import dev.cogitor.signal.repository.MessageRepository;
import dev.cogitor.signal.repository.ProcessingEventRepository;
import dev.cogitor.signal.repository.ProcessorConfigRepository;
import dev.cogitor.signal.repository.ReportRepository;
import dev.cogitor.signal.repository.RuleRepository;
import dev.cogitor.signal.repository.RuleRevisionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Round trip through SQLite for every mapper statement the pipeline tests never reach.
 *
 * <p>MyBatis resolves {@code resultType} names, column aliases, {@code <if>} branches and type handlers
 * while the statement executes, so a broken mapping stays invisible until that exact statement runs. The
 * end-to-end tests only cover the calls made by the ingest path; this test drives the remaining ones
 * (dynamic filters, optimistic updates, upsert conflict arms, batch writes) against the real database.
 * Every method runs in a transaction that is rolled back, so fixtures never leak into each other.
 */
@Transactional
@SpringBootTest
class RepositoryRoundTripTest {

    private static final Path WORK = TestEnvironment.workDir("repositories");
    private static final String SYSTEM_FOLDER = "unclassified";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestEnvironment.configure(registry, WORK);
    }

    @Autowired
    private AccountRepository accounts;
    @Autowired
    private MessageRepository messages;
    @Autowired
    private RuleRepository rules;
    @Autowired
    private FolderRepository folders;
    @Autowired
    private MessageFolderRepository messageFolders;
    @Autowired
    private MailboxStateRepository mailboxStates;
    @Autowired
    private ProcessingEventRepository events;
    @Autowired
    private ProcessorConfigRepository configs;
    @Autowired
    private RuleRevisionRepository revisions;
    @Autowired
    private ReportRepository reports;
    @Autowired
    private MessageReportRepository answers;

    /**
     * Timestamps are stored truncated to seconds, so fixtures use the same precision as the type handler.
     */
    private Instant base;
    private long accountId;
    private long folderId;

    @BeforeEach
    void createAccountAndFolder() {
        base = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        accountId = accounts.insert(account("seed", true));
        folderId = folders.insert(folder("seed-folder", 100));
    }

    @Test
    @DisplayName("accounts: lookup, optimistic update and poll markers")
    void accountLookupsAndPollMarkers() {
        MailAccount inserted = accounts.findById(accountId).orElseThrow();
        assertThat(inserted.name()).isEqualTo("seed");
        assertThat(inserted.protocol()).isEqualTo(MailAccount.Protocol.IMAP);
        assertThat(inserted.security()).isEqualTo(MailAccount.SecurityMode.SSL);
        assertThat(inserted.postAction()).isEqualTo(MailAccount.PostAction.KEEP);
        assertThat(inserted.mailboxList()).isEqualTo("INBOX");
        assertThat(inserted.extraProps()).isEqualTo("{}");
        assertThat(inserted.enabled()).isTrue();
        assertThat(inserted.version()).isZero();
        assertThat(inserted.lastPollAt()).isNull();
        assertThat(inserted.lastError()).isNull();
        assertThat(accounts.findByName("seed")).isPresent();
        assertThat(accounts.findByName("no-such-account")).isEmpty();
        assertThat(accounts.findById(-1L)).isEmpty();
        assertThat(accounts.findAll()).extracting(MailAccount::name).contains("seed");
        assertThat(accounts.findEnabled()).extracting(MailAccount::id).contains(accountId);

        // the stamp comes from the statement argument, never from the (stale) record
        Instant stamped = base.plusSeconds(60);
        assertThat(accounts.updateAt(inserted.toBuilder().host("mirror.example").build(), stamped)).isTrue();
        MailAccount updated = accounts.findById(accountId).orElseThrow();
        assertThat(updated.host()).isEqualTo("mirror.example");
        assertThat(updated.updatedAt()).isEqualTo(stamped);
        assertThat(updated.version()).isEqualTo(1L);
        // the same record still carries version 0, so the optimistic guard has to reject it
        assertThat(accounts.updateAt(updated.toBuilder().version(0L).build(), stamped)).isFalse();
        assertThat(accounts.update(updated)).isTrue();

        Instant failedAt = base.plusSeconds(120);
        accounts.markFailure(accountId, failedAt, "connection refused");
        MailAccount failed = accounts.findById(accountId).orElseThrow();
        assertThat(failed.lastPollAt()).isEqualTo(failedAt);
        assertThat(failed.lastError()).isEqualTo("connection refused");
        assertThat(failed.lastSuccessAt()).isNull();

        Instant succeededAt = base.plusSeconds(180);
        accounts.markSuccess(accountId, succeededAt);
        MailAccount succeeded = accounts.findById(accountId).orElseThrow();
        assertThat(succeeded.lastPollAt()).isEqualTo(succeededAt);
        assertThat(succeeded.lastSuccessAt()).isEqualTo(succeededAt);
        // last_error is cleared by a literal NULL, which only the round trip can prove
        assertThat(succeeded.lastError()).isNull();

        accounts.delete(accountId);
        assertThat(accounts.findById(accountId)).isEmpty();
    }

    @Test
    @DisplayName("accounts: disabled rows stay out of findEnabled")
    void disabledAccountIsSkipped() {
        long disabled = accounts.insert(account("disabled", false));
        assertThat(accounts.findEnabled()).extracting(MailAccount::id).doesNotContain(disabled);
        assertThat(accounts.findAll()).extracting(MailAccount::id).contains(disabled);
    }

    @Test
    @DisplayName("folders: code uniqueness with the exclude-self branch")
    void folderCodeUniqueness() {
        long systemId = systemFolderId();
        assertThat(folders.codeTaken(SYSTEM_FOLDER, null)).isTrue();

        assertThat(folders.codeTaken("seed-folder", null)).isTrue();
        assertThat(folders.codeTaken("seed-folder", folderId)).isFalse();
        // excluding another row cannot make our own code free
        assertThat(folders.codeTaken("seed-folder", systemId)).isTrue();
        assertThat(folders.codeTaken("brand-new", null)).isFalse();
        assertThat(folders.codeTaken("brand-new", folderId)).isFalse();

        VirtualFolder folder = folders.findById(folderId).orElseThrow();
        assertThat(folder.code()).isEqualTo("seed-folder");
        assertThat(folder.system()).isFalse();
        assertThat(folder.description()).isEqualTo("seed description");
        assertThat(folders.findByCode("brand-new")).isEmpty();
        assertThat(folders.findById(-1L)).isEmpty();
    }

    @Test
    @DisplayName("folders: edit, message counters and the protected system rows")
    void folderEditAndCounters() {
        long otherId = folders.insert(folder("second-folder", 10));
        folders.update(folderId, "Renamed", null, 42);
        VirtualFolder renamed = folders.findById(folderId).orElseThrow();
        assertThat(renamed.name()).isEqualTo("Renamed");
        assertThat(renamed.sortOrder()).isEqualTo(42);
        // description is nullable and was overwritten with an explicit NULL
        assertThat(renamed.description()).isNull();

        long messageId = message("counted", base);
        messageFolders.assign(messageId, folderId, "MANUAL", 1.0, null);
        messageFolders.assign(messageId, folderId, "MANUAL", 1.0, null);
        messageFolders.assign(messageId, otherId, "DETECTOR", 0.5, "rule hit");
        assertThat(folderTotals()).containsEntry(folderId, 1L).containsEntry(otherId, 1L);

        long systemId = systemFolderId();
        assertThat(folders.delete(systemId)).isFalse();
        assertThat(folders.findByCode(SYSTEM_FOLDER)).isPresent();
        assertThat(folders.delete(otherId)).isTrue();
        assertThat(folders.findById(otherId)).isEmpty();
        // the cascade on mail_message_folder keeps the counter honest
        assertThat(folderTotals()).doesNotContainKey(otherId);
    }

    @Test
    @DisplayName("mailbox state: the upsert conflict arm keeps the previous uid")
    void mailboxStateUpsert() {
        assertThat(mailboxStates.find(accountId, "INBOX")).isEmpty();

        mailboxStates.upsert(accountId, "INBOX", 77L, 42L, base);
        MailboxState first = mailboxStates.find(accountId, "INBOX").orElseThrow();
        assertThat(first.uidValidity()).isEqualTo(77L);
        assertThat(first.lastUid()).isEqualTo(42L);
        assertThat(first.lastPollAt()).isEqualTo(base);

        // POP3-style poll: no uid known, so the stored marker must survive the conflict
        Instant later = base.plusSeconds(300);
        mailboxStates.upsert(accountId, "INBOX", 88L, null, later);
        MailboxState kept = mailboxStates.find(accountId, "INBOX").orElseThrow();
        assertThat(kept.uidValidity()).isEqualTo(88L);
        assertThat(kept.lastUid()).isEqualTo(42L);
        assertThat(kept.lastPollAt()).isEqualTo(later);

        mailboxStates.upsert(accountId, "Archive", 99L, 7L, later);
        assertThat(mailboxStates.findByAccount(accountId))
                .extracting(MailboxState::mailbox)
                .containsExactly("Archive", "INBOX");
        assertThat(mailboxStates.findByAccount(-1L)).isEmpty();
    }

    @Test
    @DisplayName("messages: insert, dedupe key and the shared timestamp stamp")
    void messageInsertAndDedupe() {
        Instant stamped = base.plusSeconds(30);
        long id = messages.insertAt(newMessage(accountId, "dedupe-me", "Invoice", "billing@example.com",
                null, base, "m/dedupe-me.eml"), stamped);
        MailMessage loaded = messages.findById(id).orElseThrow();
        assertThat(loaded.state()).isEqualTo(MailMessage.State.RECEIVED);
        assertThat(loaded.reviewStatus()).isEqualTo(MailMessage.ReviewStatus.NEW);
        // both stamps come from the same argument of the statement
        assertThat(loaded.createdAt()).isEqualTo(stamped);
        assertThat(loaded.updatedAt()).isEqualTo(stamped);
        assertThat(loaded.accountId()).isEqualTo(accountId);
        assertThat(loaded.emlPath()).isEqualTo("m/dedupe-me.eml");
        assertThat(loaded.sizeBytes()).isEqualTo(2048);
        assertThat(loaded.attachmentCount()).isEqualTo(1);
        assertThat(loaded.imapUid()).isNull();
        assertThat(loaded.uidValidity()).isNull();
        assertThat(loaded.matchedSummary()).isNull();

        assertThat(messages.dedupeExists(accountId, "dedupe-me")).isTrue();
        assertThat(messages.dedupeExists(accountId, "never-seen")).isFalse();
        // the unique key is (account_id, dedupe_key): another account may store the same message
        assertThat(messages.dedupeExists(-7L, "dedupe-me")).isFalse();
        assertThat(messages.findById(-1L)).isEmpty();
    }

    @Test
    @DisplayName("messages: every branch of the shared browser filter")
    void browserFilterBranches() {
        long otherAccount = accounts.insert(account("second", true));
        // newest first: foreign (base) > mine (base-60) > theirs (base-3600)
        long mine = messages.insert(newMessage(accountId, "m-1", "Quarterly REPORT", "billing@example.com",
                "Billing Department", base.minusSeconds(60), "m/m-1.eml"));
        long theirs = messages.insert(newMessage(accountId, "m-2", "random note", "ops@internal.io",
                null, base.minusSeconds(3600), "m/m-2.eml"));
        long foreign = messages.insert(newMessage(otherAccount, "m-3", "foreign subject", "other@example.com",
                null, base, "m/m-3.eml"));

        assertThat(messages.findPage(MessageFilter.none(), 50, 0)).extracting(MailMessage::id)
                .containsExactly(foreign, mine, theirs);
        assertThat(messages.count(MessageFilter.none())).isEqualTo(3);

        assertThat(messages.count(MessageFilter.builder().accountId(accountId).build())).isEqualTo(2);
        assertThat(messages.findPage(MessageFilter.builder().state(MailMessage.State.RECEIVED).build(), 50, 0))
                .hasSize(3);
        assertThat(messages.findPage(MessageFilter.builder().state(MailMessage.State.PROCESSED).build(), 50, 0))
                .isEmpty();
        assertThat(messages.findPage(MessageFilter.builder()
                .reviewStatus(MailMessage.ReviewStatus.NEW).build(), 50, 0)).hasSize(3);
        assertThat(messages.findPage(MessageFilter.builder()
                .reviewStatus(MailMessage.ReviewStatus.DONE).build(), 50, 0)).isEmpty();

        // the needle is trimmed and lower-cased in Java, the wildcards are added in SQL
        assertThat(messages.findPage(MessageFilter.builder().sender(" BILLING@EXAMPLE ").build(), 50, 0))
                .extracting(MailMessage::id).containsExactly(mine);
        assertThat(messages.findPage(MessageFilter.builder().sender("department").build(), 50, 0))
                .extracting(MailMessage::id).containsExactly(mine);
        assertThat(messages.findPage(MessageFilter.builder().subject("report").build(), 50, 0))
                .extracting(MailMessage::id).containsExactly(mine);
        assertThat(messages.findPage(MessageFilter.builder().subject("   ").build(), 50, 0)).hasSize(3);

        assertThat(messages.findPage(MessageFilter.builder().since(base.minusSeconds(300)).build(), 50, 0))
                .extracting(MailMessage::id).containsExactly(foreign, mine);
        assertThat(messages.findPage(MessageFilter.builder().until(base.minusSeconds(300)).build(), 50, 0))
                .extracting(MailMessage::id).containsExactly(theirs);
        assertThat(messages.count(MessageFilter.builder()
                .since(base.minusSeconds(300)).until(base.minusSeconds(1)).build())).isOne();

        messageFolders.assign(mine, folderId, "MANUAL", 1.0, null);
        assertThat(messages.findPage(MessageFilter.builder().folderId(folderId).build(), 50, 0))
                .extracting(MailMessage::id).containsExactly(mine);
        assertThat(messages.count(MessageFilter.builder().folderId(folderId).build())).isOne();
        assertThat(messages.findPage(MessageFilter.builder().folderId(systemFolderId()).build(), 50, 0)).isEmpty();

        // combined predicates and the paging window
        assertThat(messages.findPage(MessageFilter.builder()
                .accountId(accountId).subject("note").build(), 50, 0))
                .extracting(MailMessage::id).containsExactly(theirs);
        assertThat(messages.findPage(MessageFilter.none(), 2, 0)).hasSize(2);
        assertThat(messages.findPage(MessageFilter.none(), 1, 2)).extracting(MailMessage::id).containsExactly(theirs);
        assertThat(messages.findPage(MessageFilter.none(), 10, 90)).isEmpty();

        // the same clause drives the bulk reprocess, so what the browser shows is what gets requeued
        assertThat(messages.findIdsMatching(MessageFilter.none(), 2)).containsExactly(foreign, mine);
        assertThat(messages.findIdsMatching(MessageFilter.none(), 10)).containsExactly(foreign, mine, theirs);
        assertThat(messages.findIdsMatching(MessageFilter.builder().accountId(accountId).build(), 10))
                .containsExactly(mine, theirs);
        assertThat(messages.findIdsMatching(MessageFilter.builder().sender("department").build(), 10))
                .containsExactly(mine);
        assertThat(messages.findIdsMatching(MessageFilter.builder()
                .since(base.minusSeconds(300)).build(), 10)).containsExactly(foreign, mine);
        assertThat(messages.findIdsMatching(MessageFilter.builder().subject("nothing").build(), 10)).isEmpty();
        messageFolders.assign(mine, folderId, "MANUAL", 1.0, null);
        assertThat(messages.findIdsMatching(MessageFilter.builder().folderId(folderId).build(), 10))
                .containsExactly(mine);
    }

    @Test
    @DisplayName("messages: keyset reader for the batch job")
    void keysetReader() {
        long first = message("k-1", base);
        long second = message("k-2", base);
        long otherAccount = accounts.insert(account("third", true));
        long foreign = messages.insert(newMessage(otherAccount, "k-3", "three", "three@example.com",
                null, base, "m/k-3.eml"));
        messages.markProcessed(first, 1L, "done");

        // only RECEIVED rows are queued, ordered by id across both accounts
        assertThat(messages.findReceivedAfter(0, 10)).extracting(MailMessage::id).containsExactly(second, foreign);
        assertThat(messages.findReceivedAfter(first, 10)).extracting(MailMessage::id).containsExactly(second, foreign);
        assertThat(messages.findReceivedAfter(second, 10)).extracting(MailMessage::id).containsExactly(foreign);
        assertThat(messages.findReceivedAfter(foreign, 10)).isEmpty();
        assertThat(messages.findReceivedAfter(0, 1)).extracting(MailMessage::id).containsExactly(second);
        assertThat(messages.findReceivedAfter(accountId, 0, 10)).extracting(MailMessage::id).containsExactly(second);
        assertThat(messages.findReceivedAfter(otherAccount, 0, 10)).extracting(MailMessage::id)
                .containsExactly(foreign);
    }

    @Test
    @DisplayName("messages: processing and review state transitions")
    void stateTransitions() {
        long processed = message("s-1", base);
        long failed = message("s-2", base);

        Instant stamped = base.plusSeconds(90);
        messages.applyProcessed(processed, 4242L, "2 folders", stamped);
        MailMessage done = messages.findById(processed).orElseThrow();
        assertThat(done.state()).isEqualTo(MailMessage.State.PROCESSED);
        assertThat(done.matchedSummary()).isEqualTo("2 folders");
        assertThat(done.jobExecutionId()).isEqualTo(4242L);
        assertThat(done.processedAt()).isEqualTo(stamped);
        assertThat(done.updatedAt()).isEqualTo(stamped);
        assertThat(done.error()).isNull();

        messages.markFailed(failed, "detector blew up");
        MailMessage broken = messages.findById(failed).orElseThrow();
        assertThat(broken.state()).isEqualTo(MailMessage.State.FAILED);
        assertThat(broken.error()).isEqualTo("detector blew up");
        assertThat(broken.processedAt()).isNotNull();

        messages.applyFailed(failed, "second attempt failed", base.plusSeconds(120));
        assertThat(messages.findById(failed).orElseThrow().error()).isEqualTo("second attempt failed");

        // applyProcessed clears the error column of a previously failed row
        messages.applyProcessed(failed, 9L, "recovered", base.plusSeconds(150));
        MailMessage repaired = messages.findById(failed).orElseThrow();
        assertThat(repaired.error()).isNull();
        assertThat(repaired.state()).isEqualTo(MailMessage.State.PROCESSED);

        messages.updateReviewStatus(List.of(processed, failed), MailMessage.ReviewStatus.IN_REVIEW);
        assertThat(messages.findById(processed).orElseThrow().reviewStatus())
                .isEqualTo(MailMessage.ReviewStatus.IN_REVIEW);
        assertThat(messages.findById(failed).orElseThrow().reviewStatus())
                .isEqualTo(MailMessage.ReviewStatus.IN_REVIEW);
        // the empty guard has to keep the foreach from producing an "IN ()" clause
        assertThatCode(() -> messages.updateReviewStatus(List.of(), MailMessage.ReviewStatus.DONE))
                .doesNotThrowAnyException();
        messages.updateReviewStatus(List.of(processed), MailMessage.ReviewStatus.ARCHIVED);
        assertThat(messages.findById(processed).orElseThrow().reviewStatus())
                .isEqualTo(MailMessage.ReviewStatus.ARCHIVED);

        messages.scheduleReprocess(List.of(processed, failed));
        MailMessage rescheduled = messages.findById(processed).orElseThrow();
        assertThat(rescheduled.state()).isEqualTo(MailMessage.State.RECEIVED);
        assertThat(rescheduled.processedAt()).isNull();
        assertThat(rescheduled.error()).isNull();
        // the summary of the previous run is not part of the queue reset
        assertThat(rescheduled.matchedSummary()).isEqualTo("2 folders");
        assertThat(messages.findById(failed).orElseThrow().matchedSummary()).isEqualTo("recovered");
        assertThatCode(() -> messages.scheduleReprocess(List.of())).doesNotThrowAnyException();

        messages.markProcessed(processed, 10L, "again");
        messages.markFailed(failed, "final attempt");
        assertThat(messages.countByState(MailMessage.State.RECEIVED)).isZero();
        assertThat(messages.countGroupedByState())
                .containsEntry(MailMessage.State.PROCESSED, 1L)
                .containsEntry(MailMessage.State.FAILED, 1L)
                .doesNotContainKey(MailMessage.State.RECEIVED);

        // the triage a rule names writes NEW and nothing else: a status somebody chose by hand outranks it,
        // and the grouping the dashboard reads is the only place the decision shows up
        long fresh = message("s-3", base);
        messages.applyRuleReviewStatus(fresh, MailMessage.ReviewStatus.DONE, base.plusSeconds(200));
        MailMessage triaged = messages.findById(fresh).orElseThrow();
        assertThat(triaged.reviewStatus()).isEqualTo(MailMessage.ReviewStatus.DONE);
        assertThat(triaged.updatedAt()).isEqualTo(base.plusSeconds(200));
        assertThat(triaged.state()).isEqualTo(MailMessage.State.RECEIVED);
        messages.applyRuleReviewStatus(processed, MailMessage.ReviewStatus.NEW, base.plusSeconds(210));
        messages.applyRuleReviewStatus(failed, MailMessage.ReviewStatus.NEW, base.plusSeconds(210));
        assertThat(messages.findById(processed).orElseThrow().reviewStatus())
                .isEqualTo(MailMessage.ReviewStatus.ARCHIVED);
        assertThat(messages.findById(failed).orElseThrow().reviewStatus())
                .isEqualTo(MailMessage.ReviewStatus.IN_REVIEW);
        assertThat(messages.countGroupedByReviewStatus())
                .containsEntry(MailMessage.ReviewStatus.ARCHIVED, 1L)
                .containsEntry(MailMessage.ReviewStatus.IN_REVIEW, 1L)
                .containsEntry(MailMessage.ReviewStatus.DONE, 1L)
                .doesNotContainKey(MailMessage.ReviewStatus.NEW);
    }

    @Test
    @DisplayName("messages: eml audit queries")
    void emlAuditQueries() {
        long present = message("e-1", base);
        long missing = messages.insert(newMessage(accountId, "e-2", "gone", "two@example.com",
                null, base, ""));

        assertThat(messages.allEmlPaths()).contains("m/e-1.eml");
        assertThat(messages.findIdsMissingEml()).containsExactly(missing);
        assertThat(present).isNotEqualTo(missing);
    }

    @Test
    @DisplayName("rules: header row plus ordered conditions")
    void ruleRoundTrip() {
        long id = rules.insert(rule("invoice-rule", true, List.of(
                condition(RuleCondition.Field.SUBJECT, RuleCondition.Operator.CONTAINS, "invoice", false),
                condition(RuleCondition.Field.FROM, RuleCondition.Operator.EQUALS, "billing@example.com", true))));

        MailRule loaded = rules.findById(id).orElseThrow();
        assertThat(loaded.name()).isEqualTo("invoice-rule");
        assertThat(loaded.enabled()).isTrue();
        assertThat(loaded.priority()).isEqualTo(5);
        assertThat(loaded.matchMode()).isEqualTo(MailRule.MatchMode.ANY);
        assertThat(loaded.stopOnMatch()).isTrue();
        assertThat(loaded.reviewStatus()).isNull();
        assertThat(loaded.targetFolderId()).isEqualTo(folderId);
        assertThat(loaded.createdAt()).isEqualTo(base);
        // the editor order is stored as position, so the read list keeps it
        assertThat(loaded.conditions()).extracting(RuleCondition::field)
                .containsExactly(RuleCondition.Field.SUBJECT, RuleCondition.Field.FROM);
        assertThat(loaded.conditions()).extracting(RuleCondition::operator)
                .containsExactly(RuleCondition.Operator.CONTAINS, RuleCondition.Operator.EQUALS);
        assertThat(loaded.conditions()).extracting(RuleCondition::position).containsExactly(0, 1);
        assertThat(loaded.conditions()).allSatisfy(condition -> {
            assertThat(condition.ruleId()).isEqualTo(id);
            assertThat(condition.id()).isNotNull();
        });

        long disabled = rules.insert(rule("quiet-rule", false, List.of()));
        assertThat(rules.findEnabled()).extracting(MailRule::id).contains(id).doesNotContain(disabled);
        assertThat(rules.findAll()).extracting(MailRule::id).contains(id, disabled);
        assertThat(rules.findById(-1L)).isEmpty();

        // an update rewrites the children instead of appending to them
        rules.update(loaded.toBuilder()
                .name("renamed-rule")
                .conditions(List.of(condition(RuleCondition.Field.SIZE, RuleCondition.Operator.GT, "1024", false)))
                .build());
        MailRule updated = rules.findById(id).orElseThrow();
        assertThat(updated.name()).isEqualTo("renamed-rule");
        assertThat(updated.conditions()).hasSize(1);
        assertThat(updated.conditions().getFirst().field()).isEqualTo(RuleCondition.Field.SIZE);
        assertThat(updated.conditions().getFirst().value()).isEqualTo("1024");
        assertThat(updated.conditions().getFirst().position()).isZero();

        // the triage a rule names is a column of its own, and taking it away is a write rather than an absent read
        rules.update(updated.toBuilder().reviewStatus(MailMessage.ReviewStatus.DONE).build());
        assertThat(rules.findById(id).orElseThrow().reviewStatus()).isEqualTo(MailMessage.ReviewStatus.DONE);
        rules.update(rules.findById(id).orElseThrow().toBuilder().reviewStatus(null).build());
        assertThat(rules.findById(id).orElseThrow().reviewStatus()).isNull();

        // a null child list empties the rule without touching the header
        rules.replaceConditions(id, null);
        assertThat(rules.findById(id).orElseThrow().conditions()).isEmpty();

        rules.delete(id);
        assertThat(rules.findById(id)).isEmpty();
        assertThat(rules.selectAllConditions()).noneSatisfy(condition ->
                assertThat(condition.ruleId()).isEqualTo(id));
    }

    @Test
    @DisplayName("rule conditions: a nullable operand and the negate flag survive the round trip")
    void ruleConditionWithNullValue() {
        long id = rules.insert(rule("header-rule", true, List.of(
                condition(RuleCondition.Field.ANY_HEADER, RuleCondition.Operator.CONTAINS, null, false),
                condition(RuleCondition.Field.LIST_ID, RuleCondition.Operator.CONTAINS, "news.example.org",
                        false, true))));

        List<RuleCondition> stored = rules.findById(id).orElseThrow().conditions();
        assertThat(stored.getFirst().value()).isNull();
        assertThat(stored.getFirst().caseSensitive()).isFalse();
        assertThat(stored.getFirst().negate()).isFalse();
        assertThat(stored.getLast().negate()).isTrue();
    }

    @Test
    @DisplayName("rule revisions: the definition snapshot outlives the rule")
    void ruleRevisions() {
        long id = rules.insert(rule("historic", true, List.of(
                condition(RuleCondition.Field.SUBJECT, RuleCondition.Operator.CONTAINS, "invoice", false),
                condition(RuleCondition.Field.LIST_ID, RuleCondition.Operator.CONTAINS, "news.example.org",
                        false, true))));
        revisions.record(rules.findById(id).orElseThrow(), RuleRevision.Action.CREATED);
        revisions.record(rules.findById(id).orElseThrow().toBuilder()
                .enabled(false)
                .reviewStatus(MailMessage.ReviewStatus.DONE)
                .build(), RuleRevision.Action.DISABLED);

        List<RuleRevision> history = revisions.findByRuleId(id, RuleRevisionRepository.HISTORY_SIZE);
        // newest first, so the reader sees the current state at the top
        assertThat(history).extracting(RuleRevision::action)
                .containsExactly(RuleRevision.Action.DISABLED, RuleRevision.Action.CREATED);
        RuleRevision latest = history.getFirst();
        assertThat(latest.id()).isNotNull();
        assertThat(latest.ruleId()).isEqualTo(id);
        assertThat(latest.name()).isEqualTo("historic");
        assertThat(latest.enabled()).isFalse();
        assertThat(latest.matchMode()).isEqualTo(MailRule.MatchMode.ANY);
        assertThat(latest.priority()).isEqualTo(5);
        assertThat(latest.targetFolderId()).isEqualTo(folderId);
        assertThat(latest.stopOnMatch()).isTrue();
        // the triage is snapshotted as well, so a message that reads DONE can be traced to the rule that said it
        assertThat(latest.reviewStatus()).isEqualTo(MailMessage.ReviewStatus.DONE);
        assertThat(history.getLast().reviewStatus()).isNull();
        assertThat(latest.createdAt()).isNotNull();
        // the operand of the inverted predicate is stored, not just the flag
        assertThat(latest.definition())
                .isEqualTo("SUBJECT CONTAINS invoice OR NOT LIST_ID CONTAINS news.example.org");
        assertThat(revisions.findByRuleId(id, 1)).singleElement().satisfies(row ->
                assertThat(row.action()).isEqualTo(RuleRevision.Action.DISABLED));

        // no foreign key: deleting the rule must not erase the explanation of past assignments
        rules.delete(id);
        assertThat(revisions.findByRuleId(id, RuleRevisionRepository.HISTORY_SIZE)).hasSize(2);
        assertThat(revisions.findByRuleId(-1L, RuleRevisionRepository.HISTORY_SIZE)).isEmpty();
    }

    @Test
    @DisplayName("report templates: predicates, columns and the code uniqueness")
    void reportDefinitionRoundTrip() {
        long id = reports.insert(report("roundtrip-report", true, 7, List.of(
                condition(RuleCondition.Field.FROM_DOMAIN, RuleCondition.Operator.EQUALS, "linkedin.com", false),
                condition(RuleCondition.Field.LIST_ID, RuleCondition.Operator.CONTAINS, "jobs.example", false,
                        true)), List.of(
                column("position", ReportField.Source.SUBJECT, null, "job: (.+)", 1, ReportField.Pick.FIRST, true),
                column("apply_link", ReportField.Source.LINK, null, "linkedin\\.com/jobs/(\\d+)", 1,
                        ReportField.Pick.FIRST, true))));

        ReportDefinition loaded = reports.findById(id).orElseThrow();
        assertThat(loaded.name()).isEqualTo("Roundtrip-report");
        assertThat(loaded.priority()).isEqualTo(7);
        assertThat(loaded.matchMode()).isEqualTo(MailRule.MatchMode.ALL);
        assertThat(loaded.linkField()).isEqualTo("apply_link");
        // a template that was written without the list of a message answers one row per message
        assertThat(loaded.splits()).isFalse();
        assertThat(loaded.linkBase()).isNull();
        assertThat(loaded.conditions()).extracting(RuleCondition::position).containsExactly(0, 1);
        assertThat(loaded.conditions().getFirst().value()).isEqualTo("linkedin.com");
        // the inverted predicate keeps both its flag and its operand
        assertThat(loaded.conditions().getLast().negate()).isTrue();
        assertThat(loaded.fields()).extracting(ReportField::fieldKey).containsExactly("position", "apply_link");
        ReportField link = loaded.fields().getLast();
        assertThat(link.source()).isEqualTo(ReportField.Source.LINK);
        assertThat(link.headerName()).isNull();
        assertThat(link.groupNo()).isEqualTo(1);
        assertThat(link.required()).isTrue();
        assertThat(loaded.definition())
                .isEqualTo("FROM_DOMAIN EQUALS linkedin.com AND NOT LIST_ID CONTAINS jobs.example");
        assertThat(loaded.createdAt()).isEqualTo(base);
        assertThat(loaded.updatedAt()).isEqualTo(base);

        assertThat(reports.codeTaken("roundtrip-report", null)).isTrue();
        assertThat(reports.codeTaken("roundtrip-report", id)).isFalse();
        // excluding another row cannot make a taken code free
        assertThat(reports.codeTaken("roundtrip-report", seededReportId())).isTrue();
        assertThat(reports.codeTaken("brand-new-report", null)).isFalse();
        assertThat(reports.findByCode("roundtrip-report")).isPresent();
        assertThat(reports.findByCode("no-such-report")).isEmpty();
        assertThat(reports.findById(-1L)).isEmpty();

        // priority orders the templates, and the paused one stays out of the extraction snapshot
        long paused = reports.insert(report("paused-report", false, 6, List.of(), List.of()));
        assertThat(reports.findEnabled()).extracting(ReportDefinition::id).startsWith(id).doesNotContain(paused);
        assertThat(reports.findAll()).extracting(ReportDefinition::id).contains(id, paused);

        // an update rewrites the columns instead of appending to them, so a renamed key leaves no ghost behind
        reports.update(loaded.toBuilder()
                .name("renamed-report")
                .linkBase("https://www.freelancer.com")
                .rowPattern("(?s)Budget: .+?(?=\\nBudget:|\\z)")
                .fields(List.of(column("company", ReportField.Source.SUBJECT, "X-Mailer", "at (.+)", 2,
                        ReportField.Pick.LAST, false)))
                .build());
        ReportDefinition updated = reports.findById(id).orElseThrow();
        assertThat(updated.name()).isEqualTo("renamed-report");
        assertThat(updated.conditions()).hasSize(2);
        // a template that reads a list, and the host its paths are links on
        assertThat(updated.rowPattern()).isEqualTo("(?s)Budget: .+?(?=\\nBudget:|\\z)");
        assertThat(updated.linkBase()).isEqualTo("https://www.freelancer.com");
        assertThat(updated.splits()).isTrue();
        assertThat(updated.link("/projects/web-design/vacancy.html"))
                .isEqualTo("https://www.freelancer.com/projects/web-design/vacancy.html");
        assertThat(updated.fields()).singleElement().satisfies(field -> {
            assertThat(field.fieldKey()).isEqualTo("company");
            assertThat(field.headerName()).isEqualTo("X-Mailer");
            assertThat(field.groupNo()).isEqualTo(2);
            assertThat(field.pick()).isEqualTo(ReportField.Pick.LAST);
            assertThat(field.required()).isFalse();
        });
        assertThat(updated.updatedAt()).isAfterOrEqualTo(base);
        // the stamp of the update comes from the statement argument, exactly as the accounts do it
        Instant stamped = base.plusSeconds(60);
        reports.updateReport(updated, stamped);
        assertThat(reports.findById(id).orElseThrow().updatedAt()).isEqualTo(stamped);

        reports.delete(id);
        assertThat(reports.findById(id)).isEmpty();
        assertThat(reports.selectAllConditions()).noneSatisfy(condition ->
                assertThat(condition.ruleId()).isEqualTo(id));
        reports.delete(paused);
    }

    @Test
    @DisplayName("message report values: idempotent writes, sorted pages and the retirement of a template")
    void messageReportValues() {
        long reportId = reports.insert(report("extracted", true, 5, List.of(), List.of(
                column("position", ReportField.Source.SUBJECT, null, "(.+)", 1, ReportField.Pick.FIRST, true),
                column("company", ReportField.Source.SUBJECT, null, "at (.+)", 1, ReportField.Pick.FIRST, true))));
        long first = message("e-1", base);
        long second = message("e-2", base.plusSeconds(60));
        answers.persist(first, List.of(extraction(first, reportId, true, "Engineer", "Beta")));
        // a column that stopped hitting is stored as an unmatched null instead of being left out
        answers.persist(second, List.of(new MessageReportRepository.Extraction(second, reportId, 11L, 0, false,
                List.of(
                        new MessageReportRepository.Value("position", "Clerk", true),
                        new MessageReportRepository.Value("company", null, false)))));

        assertThat(answers.valuesFor(reportId, List.of(first, second)).get(row(first)))
                .extracting(MessageReportRepository.Value::fieldKey, MessageReportRepository.Value::value)
                .containsExactly(tuple("position", "Engineer"), tuple("company", "Beta"));
        assertThat(answers.valuesFor(reportId, List.of(second)).get(row(second))).last()
                .satisfies(value -> {
                    assertThat(value.matched()).isFalse();
                    assertThat(value.value()).isNull();
                });
        assertThat(answers.valuesFor(reportId, List.of())).isEmpty();

        // the stored column is what a page is sorted and searched by, without reading a single EML
        assertThat(answers.rows(reportId, null, null, null, false, false, "company", true, 10, 0))
                .extracting(MessageReportRepository.RowView::messageId).containsExactly(first, second);
        assertThat(answers.rows(reportId, null, null, null, false, false, "company", false, 10, 0))
                .extracting(MessageReportRepository.RowView::messageId).containsExactly(second, first);
        assertThat(answers.rows(reportId, null, null, null, false, false, null, true, 10, 0))
                .extracting(MessageReportRepository.RowView::subject, MessageReportRepository.RowView::fromAddr)
                .containsExactly(tuple("subject e-2", "e-2@example.com"), tuple("subject e-1", "e-1@example.com"));
        assertThat(answers.rows(reportId, "beta", null, null, false, false, null, true, 10, 0)).singleElement()
                .satisfies(row -> assertThat(row.messageId()).isEqualTo(first));
        assertThat(answers.rows(reportId, null, base.plusSeconds(30), null, false, false, null, true, 10, 0))
                .singleElement().satisfies(row -> assertThat(row.messageId()).isEqualTo(second));
        assertThat(answers.rows(reportId, null, null, base.plusSeconds(30), false, false, null, true, 10, 0))
                .singleElement().satisfies(row -> assertThat(row.messageId()).isEqualTo(first));
        assertThat(answers.countRows(reportId, null, null, null, false, false)).isEqualTo(2);
        assertThat(answers.countRows(reportId, null, null, null, true, false)).isEqualTo(1);
        assertThat(answers.countRows(reportId, "nothing-matches", null, null, false, false)).isZero();
        assertThat(answers.rows(reportId, null, null, null, false, false, null, true, 1, 1)).singleElement()
                .satisfies(row -> assertThat(row.complete()).isTrue());
        assertThat(answers.rows(-1L, null, null, null, false, false, null, true, 10, 0)).isEmpty();

        // reprocessing overwrites the header instead of accumulating answer sets
        answers.persist(first, List.of(extraction(first, reportId, true, "Engineer", "Beta")));
        assertThat(answers.countRows(reportId, null, null, null, false, false)).isEqualTo(2);
        // renaming a column drops its old rows rather than keeping a ghost key
        answers.persist(first, List.of(new MessageReportRepository.Extraction(first, reportId, 12L, 0, true,
                List.of(
                        new MessageReportRepository.Value("role", "Engineer", true),
                        new MessageReportRepository.Value("company", "Beta", true)))));
        assertThat(answers.valuesFor(reportId, List.of(first)).get(row(first)))
                .extracting(MessageReportRepository.Value::fieldKey).containsExactly("role", "company");

        // the snapshot a re-extract queues is the newest first, capped at what the bulk run may take
        assertThat(answers.selectMessageIds(reportId, 1)).containsExactly(second);
        assertThat(answers.selectMessageIds(reportId, 10)).containsExactly(second, first);
        assertThat(answers.selectMessageIds(-1L, 10)).isEmpty();

        MessageReportRepository.Stat stat = answers.statsByReport().get(reportId);
        assertThat(stat.total()).isEqualTo(2);
        assertThat(stat.incomplete()).isEqualTo(1);
        assertThat(stat.lastAt()).isNotNull();

        // a letter the operator threw away stopped owing a lead, and its answers leave the table with it - the
        // card counting the same rows the report opens, while the extraction it came from stays on record
        messages.updateReviewStatus(List.of(second), MailMessage.ReviewStatus.ARCHIVED);
        assertThat(answers.countRows(reportId, null, null, null, false, false)).isEqualTo(1);
        assertThat(answers.countRows(reportId, null, null, null, true, false)).isZero();
        assertThat(answers.rows(reportId, null, null, null, false, false, null, true, 10, 0))
                .extracting(MessageReportRepository.RowView::messageId).containsExactly(first);
        assertThat(answers.statsByReport().get(reportId).total()).isEqualTo(1);
        // the snapshot a re-extract queues is not a lead list: closed mail keeps its template applied
        assertThat(answers.selectMessageIds(reportId, 10)).containsExactly(second, first);

        // asking for closed mail returns the archive of the template, marked with the decision that hid it
        assertThat(answers.rows(reportId, null, null, null, false, true, null, true, 10, 0))
                .first().satisfies(row -> {
                    assertThat(row.messageId()).isEqualTo(second);
                    assertThat(row.reviewStatus()).isEqualTo(MailMessage.ReviewStatus.ARCHIVED);
                    assertThat(row.closed()).isTrue();
                });
        assertThat(answers.rows(reportId, null, null, null, false, true, null, true, 10, 0))
                .element(1).satisfies(row -> assertThat(row.closed()).isFalse());
        assertThat(answers.countRows(reportId, null, null, null, true, true)).isEqualTo(1);
        messages.updateReviewStatus(List.of(second), MailMessage.ReviewStatus.NEW);

        // a template the message no longer belongs to is retired, a paused one keeps its answers
        long paused = reports.insert(report("paused-report", false, 6, List.of(), List.of()));
        answers.replace(new MessageReportRepository.Extraction(first, paused, 13L, 0, true,
                List.of(new MessageReportRepository.Value("kept", "yes", true))));
        answers.persist(first, List.of());
        assertThat(answers.valuesFor(paused, List.of(first))).containsKey(row(first));
        assertThat(answers.valuesFor(reportId, List.of(first))).isEmpty();
        assertThat(answers.countRows(reportId, null, null, null, false, false)).isEqualTo(1);

        // the value rows hang off the template, so deleting it takes them with it
        reports.delete(paused);
        assertThat(answers.valuesFor(paused, List.of(first))).isEmpty();
        reports.delete(reportId);
    }

    @Test
    @DisplayName("message report values: one answer row per item of a split message")
    void splitReportRows() {
        long reportId = reports.insert(report("digest", true, 5, List.of(), List.of(
                column("title", ReportField.Source.BODY, null, "(.+)", 1, ReportField.Pick.FIRST, true))));
        long messageId = message("d-1", base);
        answers.persist(messageId, List.of(
                item(messageId, reportId, 0, "First project"),
                item(messageId, reportId, 1, "Second project"),
                item(messageId, reportId, 2, "Third project")));

        // the pieces of one mail are separate lines of the table, in the order the message carried them
        assertThat(answers.rows(reportId, null, null, null, false, false, "title", false, 10, 0))
                .extracting(MessageReportRepository.RowView::rowNo, MessageReportRepository.RowView::sortValue)
                .containsExactly(tuple(0, "First project"), tuple(1, "Second project"),
                        tuple(2, "Third project"));
        assertThat(answers.valuesFor(reportId, List.of(messageId)).get(new MessageReportRepository.RowKey(
                messageId, 1)))
                .singleElement().satisfies(value -> assertThat(value.value()).isEqualTo("Second project"));
        // a search that hits one item names that item, not the whole message
        assertThat(answers.rows(reportId, "second", null, null, false, false, null, true, 10, 0)).singleElement()
                .satisfies(row -> assertThat(row.rowNo()).isEqualTo(1));
        // and the re-extract snapshot asks for the message once, however many rows it answered
        assertThat(answers.selectMessageIds(reportId, 10)).containsExactly(messageId);
        assertThat(answers.statsByReport().get(reportId).total()).isEqualTo(3);

        // a digest that grew shorter loses the rows it no longer has, of the header and of the values alike
        answers.persist(messageId, List.of(item(messageId, reportId, 0, "First project")));
        assertThat(answers.countRows(reportId, null, null, null, false, false)).isEqualTo(1);
        assertThat(answers.valuesFor(reportId, List.of(messageId))).hasSize(1);
        reports.delete(reportId);
    }

    @Test
    @DisplayName("message folders: idempotent assign, batch read and removal")
    void messageFolderLinks() {
        long early = folders.insert(folder("early-folder", 1));
        long messageId = message("f-1", base);
        long otherMessage = message("f-2", base);

        messageFolders.assign(messageId, folderId, "DETECTOR", 0.75, "matched subject");
        messageFolders.assign(messageId, folderId, "DETECTOR", 0.75, "matched subject");
        messageFolders.assignAll(List.of(
                new MessageFolderRepository.Assignment(messageId, early, "MANUAL", 1.0, null),
                new MessageFolderRepository.Assignment(otherMessage, early, "RULE", 0.5, "rule hit")));

        // sort_order wins over the insertion order
        assertThat(messageFolders.findByMessage(messageId)).extracting(MessageFolderRepository.FolderLink::code)
                .containsExactly("early-folder", "seed-folder");
        assertThat(messageFolders.findByMessage(messageId)).extracting(MessageFolderRepository.FolderLink::source)
                .containsExactly("MANUAL", "DETECTOR");
        assertThat(messageFolders.findByMessage(messageId).getFirst().reason()).isNull();
        assertThat(messageFolders.findByMessage(messageId).getLast().reason()).isEqualTo("matched subject");
        assertThat(messageFolders.findByMessage(-1L)).isEmpty();

        Map<Long, List<MessageFolderRepository.FolderLink>> batch =
                messageFolders.findForMessages(List.of(messageId, otherMessage, -1L));
        assertThat(batch).hasSize(2);
        assertThat(batch.get(messageId)).hasSize(2);
        assertThat(batch.get(otherMessage)).singleElement()
                .satisfies(link -> assertThat(link.reason()).isEqualTo("rule hit"));
        assertThat(batch.get(-1L)).isNull();
        assertThat(messageFolders.findForMessages(List.of())).isEmpty();

        messageFolders.remove(messageId, folderId);
        assertThat(messageFolders.findByMessage(messageId)).hasSize(1);
        assertThatCode(() -> messageFolders.remove(messageId, folderId)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("processing events: newest first with the resolved folder name")
    void processingEvents() {
        long messageId = message("p-1", base);
        events.addAll(List.of(
                new ProcessingEventRepository.Event(messageId, "DETECTOR", "attachment", true, folderId,
                        "pdf attached", 100L),
                new ProcessingEventRepository.Event(messageId, "RULE", "invoice-rule", false, null, null, null)));

        List<ProcessingEventRepository.EventView> views = events.findByMessage(messageId);
        assertThat(views).hasSize(2);
        // the audit trail is read newest first, so the rule evaluation comes before the detector
        assertThat(views.getFirst().stage()).isEqualTo("RULE");
        assertThat(views.getFirst().refKey()).isEqualTo("invoice-rule");
        assertThat(views.getFirst().matched()).isFalse();
        assertThat(views.getFirst().folderName()).isNull();
        assertThat(views.getFirst().reason()).isNull();
        assertThat(views.getLast().stage()).isEqualTo("DETECTOR");
        assertThat(views.getLast().matched()).isTrue();
        assertThat(views.getLast().folderName()).isEqualTo("Seed-folder");
        assertThat(views.getLast().reason()).isEqualTo("pdf attached");
        assertThat(views.getLast().createdAt()).isNotNull();
        assertThat(events.findByMessage(-1L)).isEmpty();
    }

    @Test
    @DisplayName("processing events: the counts of the processors page, per stage and windowed")
    void processingEventStats() {
        long processed = message("stat-1", base);
        long received = message("stat-2", base.plusSeconds(60));
        messages.markProcessed(processed, 100L, "Seed-folder");
        events.addAll(List.of(
                new ProcessingEventRepository.Event(processed, "DETECTOR", "attachment", true, folderId,
                        "pdf attached", 100L),
                new ProcessingEventRepository.Event(processed, "RULE", "rules", false, null, null, 100L),
                // the same stage on a message that never finished processing, so it must not be counted
                new ProcessingEventRepository.Event(received, "DETECTOR", "attachment", true, folderId,
                        "pdf attached", 101L)));

        List<ProcessingEventRepository.Stat> stats = events.stats(10);
        assertThat(stats).extracting(ProcessingEventRepository.Stat::refKey)
                .containsExactly("attachment", "rules");
        assertThat(stats.getFirst().evaluated()).isEqualTo(1);
        assertThat(stats.getFirst().matched()).isEqualTo(1);
        // a stage that ran and found nothing still reports its runs: that is what tells the page the switch works
        assertThat(stats.getLast().evaluated()).isEqualTo(1);
        assertThat(stats.getLast().matched()).isZero();

        // the window is the newest processed messages, so a second one both deepens the count and drops out
        messages.markProcessed(received, 101L, "Seed-folder");
        assertThat(events.stats(1)).extracting(ProcessingEventRepository.Stat::refKey).containsExactly("attachment");
        assertThat(events.stats(2)).extracting(ProcessingEventRepository.Stat::evaluated)
                .containsExactly(2L, 1L);
        assertThat(events.stats(0)).isEmpty();
    }

    @Test
    @DisplayName("processor config: the processor_key alias and both write statements")
    void processorConfigRoundTrip() {
        assertThat(configs.findByKey("no-such-detector")).isEmpty();

        configs.insert("roundtrip.detector", 500, "{\"threshold\":0.4}");
        ProcessorConfigRepository.ProcessorConfig inserted = configs.findByKey("roundtrip.detector").orElseThrow();
        assertThat(inserted.key()).isEqualTo("roundtrip.detector");
        assertThat(inserted.enabled()).isTrue();
        assertThat(inserted.priority()).isEqualTo(500);
        assertThat(inserted.paramsJson()).isEqualTo("{\"threshold\":0.4}");
        assertThat(inserted.targetFolderId()).isNull();
        assertThat(inserted.stopOnMatch()).isFalse();
        assertThat(inserted.updatedAt()).isNotNull();
        assertThat(configs.findAll()).extracting(ProcessorConfigRepository.ProcessorConfig::key)
                .contains("roundtrip.detector");

        configs.update("roundtrip.detector", false, 510, folderId, true, "{\"threshold\":0.9}");
        ProcessorConfigRepository.ProcessorConfig updated = configs.findByKey("roundtrip.detector").orElseThrow();
        assertThat(updated.enabled()).isFalse();
        assertThat(updated.priority()).isEqualTo(510);
        assertThat(updated.targetFolderId()).isEqualTo(folderId);
        assertThat(updated.stopOnMatch()).isTrue();
        assertThat(updated.paramsJson()).isEqualTo("{\"threshold\":0.9}");

        // clearing the target folder binds a NULL through the same statement
        configs.update("roundtrip.detector", true, 510, null, false, "{}");
        ProcessorConfigRepository.ProcessorConfig cleared = configs.findByKey("roundtrip.detector").orElseThrow();
        assertThat(cleared.targetFolderId()).isNull();
        assertThat(cleared.enabled()).isTrue();
        assertThat(cleared.stopOnMatch()).isFalse();
    }

    private long systemFolderId() {
        return folders.findByCode(SYSTEM_FOLDER).orElseThrow().id();
    }

    private Map<Long, Long> folderTotals() {
        return folders.countMessages().stream()
                .collect(Collectors.toMap(FolderRepository.FolderCount::folderId,
                        FolderRepository.FolderCount::total));
    }

    /** Insert one message of the test account with the derived envelope; returns the generated id. */
    private long message(String dedupeKey, Instant receivedAt) {
        return messages.insert(newMessage(accountId, dedupeKey, "subject " + dedupeKey,
                dedupeKey + "@example.com", null, receivedAt, "m/" + dedupeKey + ".eml"));
    }

    private MessageRepository.NewMessage newMessage(long account, String dedupeKey, String subject,
                                                    String fromAddr, String fromName, Instant receivedAt,
                                                    String emlPath) {
        return MessageRepository.NewMessage.builder()
                .accountId(account)
                .mailbox("INBOX")
                .dedupeKey(dedupeKey)
                .subject(subject)
                .fromAddr(fromAddr)
                .fromName(fromName)
                .receivedAt(receivedAt)
                .sizeBytes(2048)
                .attachmentCount(1)
                .emlPath(emlPath)
                .build();
    }

    private MailAccount account(String name, boolean enabled) {
        return MailAccount.builder()
                .name(name)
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
                .enabled(enabled)
                .createdAt(base)
                .updatedAt(base)
                .version(0)
                .build();
    }

    private VirtualFolder folder(String code, int sortOrder) {
        return new VirtualFolder(null, code, Character.toUpperCase(code.charAt(0)) + code.substring(1),
                "seed description", false, sortOrder, base);
    }

    private MailRule rule(String name, boolean enabled, List<RuleCondition> conditions) {
        return MailRule.builder()
                .name(name)
                .enabled(enabled)
                .priority(5)
                .matchMode(MailRule.MatchMode.ANY)
                .targetFolderId(folderId)
                .stopOnMatch(true)
                .conditions(conditions)
                .createdAt(base)
                .updatedAt(base)
                .build();
    }

    private RuleCondition condition(RuleCondition.Field field, RuleCondition.Operator operator, String value,
                                   boolean caseSensitive) {
        return condition(field, operator, value, caseSensitive, false);
    }

    private RuleCondition condition(RuleCondition.Field field, RuleCondition.Operator operator, String value,
                                   boolean caseSensitive, boolean negate) {
        // ruleId and position are supplied by the statement, so these placeholders never reach a column
        return new RuleCondition(null, 0L, field, operator, value, caseSensitive, negate, 0);
    }

    /** One complete answer with both columns hitting, as the pipeline hands it to the writer. */
    private MessageReportRepository.Extraction extraction(long messageId, long reportId, boolean complete,
                                                          String position, String company) {
        return new MessageReportRepository.Extraction(messageId, reportId, 10L, 0, complete, List.of(
                new MessageReportRepository.Value("position", position, true),
                new MessageReportRepository.Value("company", company, true)));
    }

    /** One row of a report that reads a message as a list: the item number is part of the answer. */
    private MessageReportRepository.Extraction item(long messageId, long reportId, int rowNo, String title) {
        return new MessageReportRepository.Extraction(messageId, reportId, 10L, rowNo, true,
                List.of(new MessageReportRepository.Value("title", title, true)));
    }

    /** The stored line of a message that is answered as one row. */
    private MessageReportRepository.RowKey row(long messageId) {
        return new MessageReportRepository.RowKey(messageId, 0);
    }

    /** The template the seed ships with, which is the other row the code uniqueness has to see. */
    private long seededReportId() {
        return reports.findByCode("linkedin-easy-apply").orElseThrow().id();
    }

    private ReportDefinition report(String code, boolean enabled, int priority, List<RuleCondition> conditions,
                                   List<ReportField> fields) {
        return ReportDefinition.builder()
                .code(code)
                .name(Character.toUpperCase(code.charAt(0)) + code.substring(1))
                .enabled(enabled)
                .priority(priority)
                .matchMode(MailRule.MatchMode.ALL)
                .linkField("apply_link")
                .conditions(conditions)
                .fields(fields)
                .createdAt(base)
                .updatedAt(base)
                .build();
    }

    private ReportField column(String key, ReportField.Source source, String headerName, String pattern, int group,
                              ReportField.Pick pick, boolean required) {
        // reportId and position are supplied by the statement, so these placeholders never reach a column
        return new ReportField(null, 0L, key, key, source, headerName, pattern, group, pick, ", ", required, 0);
    }
}
