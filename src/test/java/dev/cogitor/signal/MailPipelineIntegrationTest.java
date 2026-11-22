package dev.cogitor.signal;

import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetupTest;
import dev.cogitor.signal.batch.JobLaunchService;
import dev.cogitor.signal.batch.StorageAuditJobConfig;
import dev.cogitor.signal.batch.StorageAuditLauncher;
import dev.cogitor.signal.domain.ApiToken;
import dev.cogitor.signal.domain.MailAccount;
import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.RuleCondition;
import dev.cogitor.signal.domain.RuleRevision;
import dev.cogitor.signal.domain.TokenScope;
import dev.cogitor.signal.mail.EmlStore;
import dev.cogitor.signal.mail.MailPollService;
import dev.cogitor.signal.mail.MailReceiverFactory;
import dev.cogitor.signal.mail.PasswordCipher;
import dev.cogitor.signal.mcp.ApiTokenService;
import dev.cogitor.signal.repository.AccountRepository;
import dev.cogitor.signal.repository.FolderRepository;
import dev.cogitor.signal.repository.MessageFilter;
import dev.cogitor.signal.repository.MessageFolderRepository;
import dev.cogitor.signal.repository.MessageRepository;
import dev.cogitor.signal.repository.ProcessingEventRepository;
import dev.cogitor.signal.web.AccountService;
import dev.cogitor.signal.web.FolderForm;
import dev.cogitor.signal.web.FolderService;
import dev.cogitor.signal.web.RuleForm;
import dev.cogitor.signal.web.RuleService;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end: a real IMAP/POP3 conversation with GreenMail, the durable queue, the batch job and the web
 * pages. The steps are ordered because they build on each other's data.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MailPipelineIntegrationTest {

    private static final Path WORK = TestEnvironment.workDir("pipeline");
    private static final String LOGIN = "inbox";
    private static final String PASSWORD = "test-password";
    private static final String ADDRESS = "inbox@example.org";
    private static final String SUBJECT = "Invoice 2026-11 ready";
    private static final String DIGEST_SUBJECT = "Quarterly digest with a logo";

    /** One pixel: the smallest picture a mail template can carry, and the only part a cid may point at. */
    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==");

    private static final String DIGEST_HTML = """
            <html><head><style>body { color: seagreen; }</style>
            <script>fetch('https://evil.example/pixel')</script></head>
            <body>
            <table width="600" cellpadding="8"><tr><td bgcolor="#f4f4f4">
              <p onclick="steal()">Quarterly <b>digest</b> <img src="cid:logo" alt="Logo"></p>
              <a href="https://example.org/report">Read the report</a>
              <img src="cid:absent">
            </td></tr></table>
            </body></html>
            """;

    private static final GreenMail GREEN_MAIL = startGreenMail();

    @Autowired
    private AccountRepository accounts;
    @Autowired
    private MessageRepository messages;
    @Autowired
    private MessageFolderRepository messageFolders;
    @Autowired
    private ProcessingEventRepository events;
    @Autowired
    private FolderRepository folders;
    @Autowired
    private PasswordCipher cipher;
    @Autowired
    private MailPollService poll;
    @Autowired
    private EmlStore emlStore;
    @Autowired
    private JobLaunchService launcher;
    @Autowired
    private StorageAuditLauncher auditLauncher;
    @Autowired
    private JobRepository jobRepository;
    @Autowired
    private FolderService folderService;
    @Autowired
    private RuleService ruleService;
    @Autowired
    private ApiTokenService tokens;
    @Autowired
    private AccountService accountService;
    @Autowired
    private MockMvc mockMvc;

    private static long imapAccountId;
    private static long messageId;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestEnvironment.configure(registry, WORK);
    }

    @BeforeAll
    static void seedMailbox() {
        GREEN_MAIL.setUser(ADDRESS, LOGIN, PASSWORD);
    }

    @AfterAll
    static void stopGreenMail() {
        GREEN_MAIL.stop();
    }

    @Test
    @Order(1)
    void secondPollOfTheSameMailboxStoresNothingNew() throws MessagingException, UnsupportedEncodingException {
        imapAccountId = createAccount(imapAccountOnly());
        deliver(SUBJECT, "Your invoice is attached.");

        MailPollService.PollResult first = poll.pollNow(account());
        MailPollService.PollResult second = poll.pollNow(account());

        assertThat(first.errors()).isEmpty();
        assertThat(first.ingested()).isEqualTo(1);
        assertThat(second.errors()).isEmpty();
        assertThat(second.ingested()).isZero();
        assertThat(second.skipped()).isEqualTo(1);

        List<MailMessage> stored = received();
        assertThat(stored).hasSize(1);
        MailMessage message = stored.getFirst();
        messageId = message.id();
        assertThat(message.subject()).isEqualTo(SUBJECT);
        assertThat(message.fromAddr()).isEqualTo("billing@example.org");
        assertThat(message.state()).isEqualTo(MailMessage.State.RECEIVED);
        assertThat(message.emlPath()).isNotBlank();
        assertThat(emlStore.exists(message.emlPath())).isTrue();
        assertThat(new String(emlStore.read(message.emlPath()), StandardCharsets.UTF_8)).contains(SUBJECT);
    }

    @Test
    @Order(2)
    void theSameMailInAnotherAccountIsStoredAgain() {
        long pop3AccountId = createAccount(pop3AccountOnly());

        MailPollService.PollResult result = poll.pollNow(accounts.findById(pop3AccountId).orElseThrow());

        assertThat(result.errors()).isEmpty();
        assertThat(result.ingested()).isEqualTo(1);
        assertThat(messages.countByState(MailMessage.State.RECEIVED)).isEqualTo(2);
    }

    @Test
    @Order(3)
    void processesTheQueueIntoVirtualFolders() {
        JobLaunchService.LaunchOutcome outcome = launcher.launchPending("test");

        assertThat(outcome.started()).isTrue();
        assertThat(outcome.executionId()).isNotNull();
        assertThat(messages.countByState(MailMessage.State.RECEIVED)).isZero();

        MailMessage processed = messages.findById(messageId).orElseThrow();
        assertThat(processed.state()).isEqualTo(MailMessage.State.PROCESSED);
        assertThat(processed.jobExecutionId()).isEqualTo(outcome.executionId());
        assertThat(processed.matchedSummary()).containsIgnoringCase("unclassified (");

        long unclassified = folders.findByCode("unclassified").orElseThrow().id();
        assertThat(messageFolders.findByMessage(messageId))
                .anySatisfy(link -> assertThat(link.code()).isEqualTo("unclassified"));
        assertThat(messageFolders.findByMessage(messageId))
                .extracting(MessageFolderRepository.FolderLink::folderId).contains(unclassified);
        assertThat(events.findByMessage(messageId)).isNotEmpty();
    }

    @Test
    @Order(4)
    void marksUnreadableMessagesFailedAndKeepsProcessing() {
        long brokenId = messages.insert(MessageRepository.NewMessage.builder()
                .accountId(imapAccountId)
                .mailbox("INBOX")
                .rfcMessageId("<broken@example.org>")
                .dedupeKey("broken-dedupe-" + System.nanoTime())
                .subject("Broken message")
                .fromAddr("broken@example.org")
                .fromName("Broken")
                .toAddrs(ADDRESS)
                .sentAt(Instant.now())
                .receivedAt(Instant.now())
                .sizeBytes(10)
                .attachmentCount(0)
                .emlPath("mail/acc-" + imapAccountId + "/2026-01/does-not-exist.eml")
                .build());

        JobLaunchService.LaunchOutcome outcome = launcher.launchPending("test");

        assertThat(outcome.started()).isTrue();
        MailMessage broken = messages.findById(brokenId).orElseThrow();
        assertThat(broken.state()).isEqualTo(MailMessage.State.FAILED);
        assertThat(broken.error()).contains("missing");
        assertThat(messages.findById(messageId).orElseThrow().state()).isEqualTo(MailMessage.State.PROCESSED);
    }

    @Test
    @Order(5)
    void reProcessingAFinishedMessageIsSafe() {
        messages.scheduleReprocess(List.of(messageId));

        JobLaunchService.LaunchOutcome outcome = launcher.launchPending("test");

        assertThat(outcome.started()).isTrue();
        long unclassified = folders.findByCode("unclassified").orElseThrow().id();
        assertThat(messageFolders.findByMessage(messageId))
                .extracting(MessageFolderRepository.FolderLink::folderId).containsOnlyOnce(unclassified);
    }

    @Test
    @Order(6)
    void servesThePagesToTheAdministrator() throws Exception {
        mockMvc.perform(get("/").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Dashboard")));
        mockMvc.perform(get("/messages").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(SUBJECT)));
        mockMvc.perform(get("/messages/" + messageId).with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("billing@example.org")));
        mockMvc.perform(get("/messages/" + messageId + "/eml").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk());
        mockMvc.perform(get("/jobs").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("processMailJob")));
        mockMvc.perform(get("/processors").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk());
        // the MCP page reads its tool legend from the registry, so the catalogue is on the rendered page
        mockMvc.perform(get("/settings/mcp").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Published tools")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("folders_list")));
    }

    @Test
    @Order(7)
    void requiresAuthentication() throws Exception {
        mockMvc.perform(get("/messages")).andExpect(status().is3xxRedirection());
    }

    @Test
    @Order(8)
    void theStorageAuditRemovesOrphansAndReportsMissingFiles() throws IOException {
        String orphan = "mail/acc-1/2026-01/orphan-eml-file.eml";
        Path orphanPath = Files.createDirectories(WORK.resolve("storage").resolve(orphan).getParent())
                .resolve("orphan-eml-file.eml");
        Files.writeString(orphanPath, "Subject: orphan");
        Files.setLastModifiedTime(orphanPath, FileTime.from(Instant.now().minus(Duration.ofHours(3))));

        StorageAuditLauncher.LaunchOutcome outcome = auditLauncher.launch("test");

        assertThat(outcome.started()).isTrue();
        JobExecution execution = jobRepository.getJobExecution(outcome.executionId());
        assertThat(execution.getJobInstance().getJobName()).isEqualTo(StorageAuditJobConfig.JOB_NAME);
        List<StepExecution> steps = List.copyOf(execution.getStepExecutions());
        assertThat(steps).singleElement().satisfies(step -> {
            assertThat(step.getStepName()).isEqualTo(StorageAuditJobConfig.STEP_NAME);
            assertThat(step.getExitStatus().getExitDescription())
                    .contains("on disk")
                    .contains("missing");
        });
        assertThat(orphanPath).doesNotExist();
    }

    private MailAccount account() {
        return accounts.findById(imapAccountId).orElseThrow();
    }

    /**
     * The whole chain of a configured rule: the web action requeues every message of the current filter,
     * the batch job reruns the pipeline, and a rule whose second predicate only holds because it is
     * negated moves the message into a folder created moments before - which is only possible if both the
     * rule cache and the folder cache noticed the writes.
     */
    @Test
    @Order(9)
    void reprocessesTheWholeFilterWithANegatedRuleCondition() throws Exception {
        long bills = folderService.create(folder("bills", "Bills"));
        long ruleId = ruleService.create(bidsButNoNewsletters(bills));

        // a filter that selects nothing only reports back, and the rule change is what needs the rerun
        mockMvc.perform(post("/messages/reprocess-filter")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .param("subject", "nothing of this kind"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("error"));
        assertThat(messages.countByState(MailMessage.State.RECEIVED)).isZero();

        // the action requeues every message of the filter and launches the job itself
        mockMvc.perform(post("/messages/reprocess-filter")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .param("subject", "invoice")
                        .param("limit", "10"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("message"));
        assertThat(messages.countByState(MailMessage.State.RECEIVED)).isZero();

        MailMessage rerouted = messages.findById(messageId).orElseThrow();
        assertThat(rerouted.state()).isEqualTo(MailMessage.State.PROCESSED);
        // the label carries the rule id, the name comes from the snapshot the service had to invalidate
        assertThat(rerouted.matchedSummary()).contains("Bills (RULE:" + ruleId + ")");
        assertThat(messageFolders.findByMessage(messageId))
                .extracting(MessageFolderRepository.FolderLink::folderId).contains(bills);
        assertThat(messages.findPage(MessageFilter.none(), 100, 0))
                .filteredOn(message -> SUBJECT.equals(message.subject()))
                .allSatisfy(message -> assertThat(message.matchedSummary()).contains("Bills (RULE:"));

        // the history explains the assignment, negated predicate included
        assertThat(ruleService.history(ruleId)).singleElement().satisfies(revision -> {
            assertThat(revision.action()).isEqualTo(RuleRevision.Action.CREATED);
            assertThat(revision.name()).isEqualTo("bids-not-newsletters");
            assertThat(revision.definition())
                    .isEqualTo("SUBJECT CONTAINS invoice AND NOT LIST_ID CONTAINS news.example.org");
        });

        // the rule page serves the stored definition snapshot rather than a recomputed one
        mockMvc.perform(get("/rules/" + ruleId + "/edit").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Change history")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("NOT LIST_ID")));
        // the overview marks the inverted predicate, so an inverted rule is not mistaken for its opposite
        mockMvc.perform(get("/rules").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("NOT</span>")));
        // and the tester replays the negated predicate against the stored EML of a real message
        mockMvc.perform(post("/rules/" + ruleId + "/test")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .param("messageId", String.valueOf(messageId)))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Rule matches message #")));
    }

    /**
     * A sign-in page that outlived its session used to dead-end the attempt on a 403 page; the chain now
     * answers it with a fresh form, and the entry point keeps steering anonymous visits as before.
     */
    @Test
    @Order(10)
    void aSignInWithoutARecognisedTokenReturnsTheForm() throws Exception {
        mockMvc.perform(post("/login")
                        .param("username", "admin")
                        .param("password", "never-read-by-the-authentication-manager"))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl("/login"));

        mockMvc.perform(get("/messages"))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl("/login"));

        // the form itself belongs to the application, and its assets are reachable without a session
        mockMvc.perform(get("/login"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Sign in")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/webjars/bootstrap")));
        mockMvc.perform(get("/webjars/bootstrap/5.3.8/css/bootstrap.min.css"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/css/app.css"))
                .andExpect(status().isOk());
    }

    /**
     * The lifecycle of a token as the operator drives it from the settings page. The secret appears in exactly
     * one response, so what is stored afterwards cannot reproduce it; and both revocation paths - disable and
     * revoke - are ordinary form posts.
     */
    @Test
    @Order(11)
    void issuesAndRevokesATokenThroughTheSettingsPage() throws Exception {
        mockMvc.perform(post("/settings/mcp")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .param("name", "assistant")
                        .param("scopes", "READ")
                        .param("scopes", "RUN"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("sbx_")));

        ApiToken issued = tokens.findAll().stream()
                .filter(token -> token.name().equals("assistant"))
                .findFirst().orElseThrow();
        assertThat(issued.tokenHash()).hasSize(64).doesNotContain("sbx_");
        assertThat(issued.granted()).containsExactlyInAnyOrder(TokenScope.READ, TokenScope.RUN);

        // an unticked scope column is refused, and the page renders the complaint instead of a redirect
        mockMvc.perform(post("/settings/mcp")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .param("name", "scopeless"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Grant at least one scope")));
        assertThat(tokens.findAll()).hasSize(1);

        mockMvc.perform(post("/settings/mcp/{id}/toggle", issued.id())
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/settings/mcp"))
                .andExpect(flash().attributeExists("message"));
        assertThat(tokens.authenticate(issued.tokenPrefix())).as("a prefix is not a secret").isEmpty();
        assertThat(tokens.require(issued.id()).enabled()).isFalse();

        mockMvc.perform(post("/settings/mcp/{id}/delete", issued.id())
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/settings/mcp"));
        assertThat(tokens.findAll()).isEmpty();
    }

    /**
     * The connection test is the one place an account is asked about, so it covers the mailboxes too: a name the
     * server does not have breaks every later poll, and a bare connect never notices - which is exactly how a
     * healthy looking account ends up failing forever. The listing is where a mailbox list should come from.
     */
    @Test
    @Order(12)
    void theConnectionTestChecksTheMailboxesTheAccountPolls() {
        long id = createAccount(accountDraft(MailAccount.Protocol.IMAP, GREEN_MAIL.getImap().getPort()).toBuilder()
                .name("greenmail-mailboxes")
                .mailboxList("INBOX, no-such-folder")
                .build());

        MailReceiverFactory.ConnectionTest broken = accountService.testConnection(id);

        assertThat(broken.success()).isFalse();
        assertThat(broken.message()).contains("no-such-folder: missing");
        assertThat(accountService.listMailboxes(id)).contains("INBOX");

        // the poll that follows the refused folder is recorded per account, so its text has to say which folder
        poll.pollNow(accounts.findById(id).orElseThrow());
        assertThat(accounts.findById(id).orElseThrow().lastError()).contains("no-such-folder");

        MailReceiverFactory.ConnectionTest working = accountService.testConnection(imapAccountId);
        assertThat(working.success()).isTrue();
        assertThat(working.message()).contains("INBOX");
    }

    /**
     * The two mistakes that used to look like health from the pages: a mailbox list the form accepted and a
     * detector that is enabled with no folder to classify into. One is refused on the spot, the other is said
     * out loud, because four of the latter add up to a pipeline that sorts nothing at all.
     */
    @Test
    @Order(13)
    void thePagesReportWhatUsedToFailSilently() throws Exception {
        mockMvc.perform(post("/accounts")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .param("name", "wildcard-account")
                        .param("protocol", "IMAP")
                        .param("security", "NONE")
                        .param("host", "127.0.0.1")
                        .param("port", "143")
                        .param("username", LOGIN)
                        .param("password", PASSWORD)
                        .param("mailboxList", "INBOX, Draft%"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("cannot contain a wildcard")));
        assertThat(accounts.findByName("wildcard-account")).isEmpty();

        mockMvc.perform(post("/processors/attachment")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .param("enabled", "true")
                        .param("priority", "10")
                        .param("paramsJson", "{\"minCount\": \"1\"}"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("message"));
        mockMvc.perform(get("/processors").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers
                        .containsString("Enabled but classifies nothing")));
    }

    /**
     * What the badge on the card promised and did not keep until now: an HTML body is shown the way the sender
     * laid it out, its {@code cid:} pictures are served from the parts of the same message, and nothing the
     * sender wrote can act inside a page that carries the operator's session.
     */
    @Test
    @Order(14)
    void anHtmlBodyIsRenderedFromThePartsOfItsOwnMessage() throws Exception {
        long id = deliverDigest();

        String page = mockMvc.perform(get("/messages/" + id).with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("class=\"mail-body\"")))
                .andReturn().getResponse().getContentAsString();

        assertThat(page).contains("/messages/" + id + "/inline?cid=logo");
        assertThat(page).contains("width=\"600\"", "bgcolor=\"#f4f4f4\"", "Quarterly <b>digest</b>");
        // a link out of a mail body leaves the page on purpose and takes neither referrer nor opener with it
        assertThat(page).contains("rel=\"noopener noreferrer nofollow\"");
        assertThat(page).doesNotContain("seagreen", "onclick", "steal()", "evil.example", "cid:absent");

        mockMvc.perform(get("/messages/" + id + "/inline").param("cid", "logo")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/png"))
                // the part is the sender's bytes, so it is served on an origin of its own
                .andExpect(header().string("Content-Security-Policy", "sandbox"))
                .andExpect(content().bytes(PNG));

        // a reference to a part the sender never attached is not a picture, and the page must not fetch one
        mockMvc.perform(get("/messages/" + id + "/inline").param("cid", "absent")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isNotFound());
    }

    private FolderForm folder(String code, String name) {
        FolderForm form = FolderForm.empty();
        form.setCode(code);
        form.setName(name);
        form.setSortOrder(20);
        return form;
    }

    private RuleForm bidsButNoNewsletters(long targetFolderId) {
        RuleForm form = RuleForm.empty();
        form.setName("bids-not-newsletters");
        form.setMatchMode(MailRule.MatchMode.ALL);
        form.setTargetFolderId(targetFolderId);
        form.setConditions(List.of(
                row(RuleCondition.Field.SUBJECT, RuleCondition.Operator.CONTAINS, "invoice", false),
                row(RuleCondition.Field.LIST_ID, RuleCondition.Operator.CONTAINS, "news.example.org", true)));
        return form;
    }

    private RuleForm.ConditionRow row(RuleCondition.Field field, RuleCondition.Operator operator, String value,
                                      boolean negate) {
        RuleForm.ConditionRow row = new RuleForm.ConditionRow();
        row.setField(field.name());
        row.setOperator(operator.name());
        row.setValue(value);
        row.setNegate(negate);
        return row;
    }

    private MailAccount imapAccountOnly() {
        return accountDraft(MailAccount.Protocol.IMAP, GREEN_MAIL.getImap().getPort());
    }

    private MailAccount pop3AccountOnly() {
        return accountDraft(MailAccount.Protocol.POP3, GREEN_MAIL.getPop3().getPort());
    }

    private MailAccount accountDraft(MailAccount.Protocol protocol, int port) {
        Instant now = Instant.now();
        return MailAccount.builder()
                .name("greenmail-" + protocol.name().toLowerCase())
                .protocol(protocol)
                .host("127.0.0.1")
                .port(port)
                .username(LOGIN)
                .secretCipher(cipher.encrypt(PASSWORD))
                .security(MailAccount.SecurityMode.NONE)
                .authType("PASSWORD")
                .mailboxList("INBOX")
                .extraProps("{}")
                .pollIntervalSec(3600)
                .readBatchSize(50)
                .postAction(MailAccount.PostAction.KEEP)
                .enabled(true)
                .createdAt(now)
                .updatedAt(now)
                .build();
    }

    private long createAccount(MailAccount account) {
        long id = accounts.insert(account);
        // the receiver base classes are stateful, so always read the row back
        assertThat(accounts.findById(id)).isPresent();
        return id;
    }

    private List<MailMessage> received() {
        return messages.findPage(MessageFilter.none(), 100, 0).stream()
                .filter(message -> message.state() == MailMessage.State.RECEIVED)
                .toList();
    }

    /**
     * A digest as a real newsletter arrives: a plain text alternative, an HTML part laid out in a table, an
     * inline picture a {@code cid:} reference points at, and the markup a hostile sender would add.
     */
    private long deliverDigest() throws Exception {
        MimeMultipart related = new MimeMultipart("related");
        MimeBodyPart html = new MimeBodyPart();
        html.setContent(DIGEST_HTML, "text/html; charset=UTF-8");
        related.addBodyPart(html);
        MimeBodyPart logo = new MimeBodyPart();
        logo.setContent(PNG, "image/png");
        logo.setHeader("Content-ID", "<logo>");
        logo.setDisposition(MimeBodyPart.INLINE);
        related.addBodyPart(logo);

        MimeMultipart alternative = new MimeMultipart("alternative");
        MimeBodyPart text = new MimeBodyPart();
        text.setContent("Quarterly digest", "text/plain; charset=UTF-8");
        alternative.addBodyPart(text);
        MimeBodyPart nested = new MimeBodyPart();
        nested.setContent(related);
        alternative.addBodyPart(nested);

        Properties properties = new Properties();
        properties.setProperty("mail.smtp.host", "127.0.0.1");
        properties.setProperty("mail.smtp.port", String.valueOf(GREEN_MAIL.getSmtp().getPort()));
        MimeMessage message = new MimeMessage(Session.getInstance(properties));
        message.setFrom(new InternetAddress("billing@example.org", "Example Billing", StandardCharsets.UTF_8.name()));
        message.setRecipients(Message.RecipientType.TO, ADDRESS);
        message.setSubject(DIGEST_SUBJECT, StandardCharsets.UTF_8.name());
        message.setContent(alternative);
        message.saveChanges();
        try (Transport transport = Session.getInstance(properties).getTransport("smtp")) {
            transport.connect("127.0.0.1", GREEN_MAIL.getSmtp().getPort(), null, null);
            transport.sendMessage(message, message.getAllRecipients());
        }

        assertThat(poll.pollNow(account()).errors()).isEmpty();
        return messages.findPage(MessageFilter.none(), 200, 0).stream()
                .filter(candidate -> DIGEST_SUBJECT.equals(candidate.subject()))
                .findFirst().orElseThrow().id();
    }

    private void deliver(String subject, String body) throws MessagingException, UnsupportedEncodingException {
        Properties properties = new Properties();
        properties.setProperty("mail.smtp.host", "127.0.0.1");
        properties.setProperty("mail.smtp.port", String.valueOf(GREEN_MAIL.getSmtp().getPort()));
        MimeMessage message = new MimeMessage(Session.getInstance(properties));
        message.setFrom(new InternetAddress("billing@example.org", "Example Billing", StandardCharsets.UTF_8.name()));
        message.setRecipients(Message.RecipientType.TO, ADDRESS);
        message.setSubject(subject, StandardCharsets.UTF_8.name());
        message.setText(body, StandardCharsets.UTF_8.name());
        try (Transport transport = Session.getInstance(properties).getTransport("smtp")) {
            transport.connect("127.0.0.1", GREEN_MAIL.getSmtp().getPort(), null, null);
            transport.sendMessage(message, message.getAllRecipients());
        }
    }

    private static GreenMail startGreenMail() {
        GreenMail greenMail = new GreenMail(ServerSetupTest.SMTP_POP3_IMAP);
        greenMail.start();
        return greenMail;
    }
}
