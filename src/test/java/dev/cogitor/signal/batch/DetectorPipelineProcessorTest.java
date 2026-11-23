package dev.cogitor.signal.batch;

import dev.cogitor.signal.detect.DetectorRegistry;
import dev.cogitor.signal.detect.DetectorSettings;
import dev.cogitor.signal.detect.FolderCache;
import dev.cogitor.signal.detect.MailContext;
import dev.cogitor.signal.detect.MailContextFactory;
import dev.cogitor.signal.detect.MailDetector;
import dev.cogitor.signal.detect.ReportExtractor;
import dev.cogitor.signal.domain.Detection;
import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.mail.EmlStore;
import dev.cogitor.signal.mail.MailProcessingException;
import dev.cogitor.signal.repository.MessageFolderRepository.Assignment;
import dev.cogitor.signal.repository.ProcessingEventRepository.Event;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * How the pipeline turns per-stage detections into folder assignments: strongest signal per folder,
 * a contained detector failure, and the fallback folder when nothing matched.
 */
class DetectorPipelineProcessorTest {

    private static final long JOB_ID = 77L;
    private static final long UNCLASSIFIED = 1L;
    private static final long FREELANCE = 10L;
    private static final long INVOICES = 20L;

    private final DetectorRegistry registry = mock(DetectorRegistry.class);
    private final EmlStore emlStore = mock(EmlStore.class);
    private final MailContextFactory contextFactory = mock(MailContextFactory.class);
    private final FolderCache folderCache = mock(FolderCache.class);
    private final ReportExtractor reports = mock(ReportExtractor.class);

    private final DetectorPipelineProcessor processor = new DetectorPipelineProcessor(registry, emlStore,
            contextFactory, folderCache, reports, new UiText(new StaticMessageSource()), JOB_ID);

    @BeforeEach
    void storeIsReadable() {
        when(emlStore.exists(any())).thenReturn(true);
        when(emlStore.read(any())).thenReturn(new byte[] {1, 2, 3});
        // the detectors under test never look at the message, so the parse step is irrelevant here
        when(contextFactory.create(any(), any())).thenReturn((MailContext) null);
        when(reports.extract(anyLong(), anyLong(), any(), anyList())).thenReturn(List.of());
        when(folderCache.snapshot()).thenReturn(new FolderCache.Snapshot(
                Map.of(UNCLASSIFIED, "Unclassified", FREELANCE, "Freelance", INVOICES, "Invoices"),
                Map.of(UNCLASSIFIED, "unclassified", FREELANCE, "freelance", INVOICES, "invoices"),
                UNCLASSIFIED));
    }

    @Test
    void keepsTheMostConfidentDetectionOfEachFolder() {
        DetectorRegistry.Stage generic = stage("domain", 10, false,
                new Detection(FREELANCE, "DETECTOR:domain", "freelancer.com", 0.4));
        DetectorRegistry.Stage rule = stage("rule", 20, false,
                new Detection(FREELANCE, "RULE:7", "bid notification", 1.0));
        when(registry.pipeline()).thenReturn(List.of(generic, rule));

        ProcessedMessage processed = processor.process(message());

        assertThat(processed.assignments()).singleElement()
                .satisfies(link -> {
                    assertThat(link.folderId()).isEqualTo(FREELANCE);
                    assertThat(link.source()).isEqualTo("RULE:7");
                    assertThat(link.confidence()).isEqualTo(1.0);
                });
        assertThat(processed.summary()).isEqualTo("Freelance (RULE:7)");
        assertThat(processed.events()).extracting(Event::refKey).containsExactly("domain", "rule");
    }

    @Test
    void collectsEveryFolderOnce() {
        when(registry.pipeline()).thenReturn(List.of(
                stage("first", 10, false, new Detection(INVOICES, "RULE:1", "invoice", 1.0)),
                stage("second", 20, false, new Detection(FREELANCE, "DETECTOR:domain", "freelancer.com", 0.6))));

        ProcessedMessage processed = processor.process(message());

        assertThat(processed.assignments()).extracting(Assignment::folderId)
                .containsExactlyInAnyOrder(INVOICES, FREELANCE);
        assertThat(processed.summary()).contains("Invoices (RULE:1)").contains("Freelance (DETECTOR:domain)");
    }

    /**
     * The templates are answered after the pipeline has filed the message, so a template scoped to a folder is
     * handed the codes of this run instead of reading the body to work out whether the message is its business.
     */
    @Test
    void handsTheFoldersOfThisRunToTheReportTemplates() {
        when(registry.pipeline()).thenReturn(List.of(
                stage("first", 10, false, new Detection(INVOICES, "RULE:1", "invoice", 1.0)),
                stage("second", 20, false, new Detection(FREELANCE, "DETECTOR:domain", "freelancer.com", 0.6))));

        processor.process(message());

        verify(reports).extract(eq(5L), eq(JOB_ID), any(), eq(List.of("invoices", "freelance")));
    }

    @Test
    void equalConfidenceKeepsTheEarlierStage() {
        when(registry.pipeline()).thenReturn(List.of(
                stage("first", 10, false, new Detection(FREELANCE, "DETECTOR:early", "early", 0.8)),
                stage("second", 20, false, new Detection(FREELANCE, "RULE:late", "late", 0.8))));

        assertThat(processor.process(message()).assignments()).singleElement()
                .satisfies(link -> assertThat(link.source()).isEqualTo("DETECTOR:early"));
    }

    /**
     * The triage is a decision about the message as a whole rather than a property of one folder, so the stage
     * that ran first answers it: a rule of a lower priority must not quietly overwrite the highest one.
     */
    @Test
    void firstStageThatNamesATriageDecidesIt() {
        when(registry.pipeline()).thenReturn(List.of(
                stage("first", 10, false, new Detection(INVOICES, "RULE:1", "invoice", 1.0)),
                stage("second", 20, false, new Detection(FREELANCE, "RULE:2", "digest", 1.0,
                        MailMessage.ReviewStatus.DONE)),
                stage("third", 30, false, new Detection(FREELANCE, "RULE:3", "noise", 1.0,
                        MailMessage.ReviewStatus.ARCHIVED))));

        ProcessedMessage processed = processor.process(message());

        assertThat(processed.reviewStatus()).isEqualTo(MailMessage.ReviewStatus.DONE);
        assertThat(processed.assignments()).extracting(Assignment::folderId)
                .containsExactlyInAnyOrder(INVOICES, FREELANCE);
    }

    @Test
    void filingWithoutSortingLeavesTheStatusAlone() {
        when(registry.pipeline()).thenReturn(List.of(
                stage("first", 10, false, new Detection(INVOICES, "RULE:1", "invoice", 1.0)),
                stage("second", 20, false, new Detection(FREELANCE, "DETECTOR:domain", "freelancer.com", 0.6))));

        assertThat(processor.process(message()).reviewStatus()).isNull();
    }

    @Test
    void stopsAfterAStageThatOwnsThePipeline() {
        AtomicInteger later = new AtomicInteger();
        DetectorRegistry.Stage stopping = stage("stopping", 10, true,
                new Detection(FREELANCE, "RULE:1", "matched", 1.0));
        DetectorRegistry.Stage neverRuns = new DetectorRegistry.Stage(
                counting("later", later, new Detection(INVOICES, "RULE:2", "also matched", 1.0)),
                settings("later", 20, false));
        when(registry.pipeline()).thenReturn(List.of(stopping, neverRuns));

        ProcessedMessage processed = processor.process(message());

        assertThat(processed.assignments()).singleElement()
                .satisfies(link -> assertThat(link.folderId()).isEqualTo(FREELANCE));
        assertThat(later).hasValue(0);
    }

    @Test
    void oneBrokenDetectorDoesNotCostTheMessage() {
        DetectorRegistry.Stage healthy = stage("healthy", 10, false,
                new Detection(INVOICES, "RULE:1", "invoice", 1.0));
        when(registry.pipeline()).thenReturn(List.of(healthy, throwing("crashing", 20)));

        ProcessedMessage processed = processor.process(message());

        assertThat(processed.assignments()).singleElement()
                .satisfies(link -> assertThat(link.folderId()).isEqualTo(INVOICES));
        // the failure is still visible in the audit trail, as a stage that matched nothing
        assertThat(processed.events()).extracting(Event::refKey).containsExactly("healthy", "crashing");
        assertThat(processed.events()).filteredOn(event -> "crashing".equals(event.refKey()))
                .singleElement().satisfies(event -> assertThat(event.matched()).isFalse());
    }

    @Test
    void unmatchedMessagesLandInTheFallbackFolder() {
        when(registry.pipeline()).thenReturn(List.of(stage("quiet", 10, false)));

        ProcessedMessage processed = processor.process(message());

        assertThat(processed.assignments()).singleElement().satisfies(link -> {
            assertThat(link.folderId()).isEqualTo(UNCLASSIFIED);
            assertThat(link.source()).isEqualTo("FALLBACK");
            assertThat(link.confidence()).isZero();
        });
        assertThat(processed.summary()).isEqualTo("Unclassified (FALLBACK)");
    }

    @Test
    void aMissingFallbackFolderFailsTheMessage() {
        when(folderCache.snapshot()).thenReturn(new FolderCache.Snapshot(Map.of(), Map.of(), null));
        when(registry.pipeline()).thenReturn(List.of());

        assertThatThrownBy(() -> processor.process(message())).isInstanceOf(MailProcessingException.class);
    }

    private static DetectorRegistry.Stage stage(String key, int priority, boolean stopOnMatch,
                                                Detection... detections) {
        return new DetectorRegistry.Stage(counting(key, new AtomicInteger(), detections),
                settings(key, priority, stopOnMatch));
    }

    private static MailDetector counting(String key, AtomicInteger calls, Detection... detections) {
        return new MailDetector() {
            @Override
            public String key() {
                return key;
            }

            @Override
            public String nameCode() {
                return key;
            }

            @Override
            public List<Detection> detect(MailContext context, DetectorSettings detectorSettings) {
                calls.incrementAndGet();
                return List.of(detections);
            }
        };
    }

    private static DetectorRegistry.Stage throwing(String key, int priority) {
        MailDetector detector = new MailDetector() {
            @Override
            public String key() {
                return key;
            }

            @Override
            public String nameCode() {
                return key;
            }

            @Override
            public List<Detection> detect(MailContext context, DetectorSettings settings) {
                throw new IllegalStateException("detector exploded");
            }
        };
        return new DetectorRegistry.Stage(detector, settings(key, priority, false));
    }

    private static DetectorSettings settings(String key, int priority, boolean stopOnMatch) {
        return new DetectorSettings(key, true, priority, null, stopOnMatch, Map.of());
    }

    private static MailMessage message() {
        return new MailMessage(5L, 1L, "INBOX", null, null, null, "dedupe", "Invoice 2026-11 ready",
                "billing@freelancer.com", "Billing", "me@example.org", null, Instant.EPOCH, Instant.EPOCH,
                2048, 1, "mail/acc-1/2026-11/x.eml", MailMessage.State.RECEIVED, MailMessage.ReviewStatus.NEW,
                null, null, null, Instant.EPOCH, null, Instant.EPOCH);
    }
}
