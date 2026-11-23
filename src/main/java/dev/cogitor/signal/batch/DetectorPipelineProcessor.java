package dev.cogitor.signal.batch;

import dev.cogitor.signal.detect.DetectorRegistry;
import dev.cogitor.signal.detect.FolderCache;
import dev.cogitor.signal.detect.MailContext;
import dev.cogitor.signal.detect.MailContextFactory;
import dev.cogitor.signal.detect.ReportExtractor;
import dev.cogitor.signal.domain.Detection;
import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.mail.EmlStore;
import dev.cogitor.signal.mail.MailProcessingException;
import dev.cogitor.signal.repository.MessageFolderRepository.Assignment;
import dev.cogitor.signal.repository.MessageReportRepository.Extraction;
import dev.cogitor.signal.repository.ProcessingEventRepository.Event;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.infrastructure.item.ItemProcessor;

import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Parses the stored EML, runs the ordered detector pipeline and collects the folder assignments.
 *
 * <p>Detector failures are contained per detector: one broken detector must not cost the message.
 * Unreadable MIME raises {@link MailProcessingException}, which the step is configured to skip.
 *
 * <p>The report templates are answered on the same parse, because extraction belongs to the run: a value
 * stored here can be sorted, exported and asked about later without opening the message again. They are
 * answered after the pipeline has filed the message, which is what lets a template scope itself to one folder
 * with the {@code FOLDER} predicate rather than re-reading the body to work out whether the message is its
 * business. A broken template is contained exactly like a broken detector - the folders of the message are
 * worth more than one column of one report.
 *
 * <p>The pipeline and the folder table are read through their caches, so a chunk costs one configuration
 * lookup instead of one per message.
 */
@Slf4j
@RequiredArgsConstructor
public class DetectorPipelineProcessor implements ItemProcessor<MailMessage, ProcessedMessage> {

    static final String FALLBACK_LABEL = "FALLBACK";
    static final String STAGE_DETECTOR = "DETECTOR";
    static final String STAGE_RULE = "RULE";

    private final DetectorRegistry registry;
    private final EmlStore emlStore;
    private final MailContextFactory contextFactory;
    private final FolderCache folderCache;
    private final ReportExtractor reports;
    private final UiText text;
    private final long jobExecutionId;

    @Override
    public ProcessedMessage process(MailMessage message) {
        MailContext context = contextFactory.create(rawOf(message), message.receivedAt());

        FolderCache.Snapshot folders = folderCache.snapshot();
        Map<Long, Detection> byFolder = new LinkedHashMap<>();
        List<Event> events = new ArrayList<>();
        MailMessage.ReviewStatus triage = null;
        for (DetectorRegistry.Stage stage : registry.pipeline()) {
            List<Detection> detections = detectQuietly(stage, context, message);
            for (Detection detection : detections) {
                byFolder.merge(detection.folderId(), detection, DetectorPipelineProcessor::moreConfident);
                // A folder keeps the strongest signal, the triage keeps the first one: which rule ran first is
                // what the administrator reads off the Rules page, and a later rule must not quietly answer it.
                if (triage == null) {
                    triage = detection.reviewStatus();
                }
            }
            events.add(toEvent(message, stage.key(), detections));
            if (!detections.isEmpty() && stage.settings().stopOnMatch()) {
                break;
            }
        }

        if (byFolder.isEmpty()) {
            Long fallbackId = folders.fallbackId();
            if (fallbackId == null) {
                throw new MailProcessingException(
                        text.of("error.folder.systemMissing", FolderCache.FALLBACK_CODE));
            }
            String reason = text.of("reason.noDetectorMatched");
            byFolder.put(fallbackId, new Detection(fallbackId, FALLBACK_LABEL, reason, 0.0));
            events.add(new Event(message.id(), STAGE_DETECTOR, FALLBACK_LABEL, true, fallbackId,
                    reason, jobExecutionId));
        }

        List<Assignment> assignments = new ArrayList<>(byFolder.size());
        List<String> folderCodes = new ArrayList<>(byFolder.size());
        StringBuilder summary = new StringBuilder();
        for (Detection detection : byFolder.values()) {
            assignments.add(new Assignment(message.id(), detection.folderId(), detection.label(),
                    detection.confidence(), detection.reason()));
            String code = folders.codeOf(detection.folderId());
            if (code != null) {
                folderCodes.add(code);
            }
            if (!summary.isEmpty()) {
                summary.append("; ");
            }
            summary.append(folders.nameOf(detection.folderId()))
                    .append(" (").append(detection.label()).append(')');
        }
        return new ProcessedMessage(message.id(), jobExecutionId, summary.toString(), triage, assignments,
                events, extractQuietly(context, message, folderCodes));
    }

    /**
     * {@code null} is the answer of a failed extraction, and the writer reads it as "leave what is stored
     * alone": a template that blew up once must not empty the report of a message that matched it before.
     *
     * <p>The folders the message was just filed into travel with the answer, because a template may scope
     * itself to one of them with {@code FOLDER} instead of reading the body all over again to decide whether
     * the message belongs to it.
     */
    private List<Extraction> extractQuietly(MailContext context, MailMessage message, List<String> folderCodes) {
        try {
            List<Extraction> answers = reports.extract(message.id(), jobExecutionId, context, folderCodes);
            return answers == null ? List.of() : answers;
        } catch (RuntimeException e) {
            log.warn("Report extraction failed on message {} (job execution {}): {}",
                    message.id(), jobExecutionId, e.toString());
            return null;
        }
    }

    private byte[] rawOf(MailMessage message) {
        if (!emlStore.exists(message.emlPath())) {
            throw new MailProcessingException(text.of("error.eml.fileMissing", message.emlPath()));
        }
        try {
            return emlStore.read(message.emlPath());
        } catch (UncheckedIOException | IllegalArgumentException e) {
            throw new MailProcessingException(text.of("error.eml.unreadable", message.emlPath()), e);
        }
    }

    private List<Detection> detectQuietly(DetectorRegistry.Stage stage, MailContext context, MailMessage message) {
        try {
            List<Detection> detections = stage.detector().detect(context, stage.settings());
            return detections == null ? List.of() : detections;
        } catch (RuntimeException e) {
            log.warn("Detector '{}' failed on message {} (job execution {}): {}",
                    stage.key(), message.id(), jobExecutionId, e.toString());
            return List.of();
        }
    }

    /**
     * A folder keeps the strongest signal it got, not the one from the first stage that mentioned it: a
     * low-confidence guess from a generic detector must not hide a confident rule hit further down the
     * pipeline. Equal confidences keep the earlier stage, so priority still breaks the tie.
     */
    private static Detection moreConfident(Detection known, Detection candidate) {
        return candidate.confidence() > known.confidence() ? candidate : known;
    }

    private Event toEvent(MailMessage message, String stageKey, List<Detection> detections) {
        boolean matched = !detections.isEmpty();
        Detection first = matched ? detections.getFirst() : null;
        String stage = matched && detections.stream().allMatch(Detection::fromRule) ? STAGE_RULE : STAGE_DETECTOR;
        return new Event(message.id(), stage, stageKey, matched,
                first == null ? null : first.folderId(),
                matched ? joinReasons(detections) : text.of("reason.noMatch"),
                jobExecutionId);
    }

    private static String joinReasons(List<Detection> detections) {
        List<String> reasons = detections.stream().map(Detection::reason).toList();
        return String.join("; ", reasons);
    }
}
