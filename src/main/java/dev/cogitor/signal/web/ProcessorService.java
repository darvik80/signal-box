package dev.cogitor.signal.web;

import dev.cogitor.signal.detect.DetectorRegistry;
import dev.cogitor.signal.detect.MailDetector;
import dev.cogitor.signal.i18n.MessageRef;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.repository.FolderRepository;
import dev.cogitor.signal.repository.ProcessingEventRepository;
import dev.cogitor.signal.repository.ProcessorConfigRepository;
import dev.cogitor.signal.repository.ProcessorConfigRepository.ProcessorConfig;
import dev.cogitor.signal.util.Json;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Drives the processors page: order, on/off switch, default folder and JSON params of every
 * {@link MailDetector} known to the application, and what each of them did to the mail that went through it.
 */
@Service
@RequiredArgsConstructor
public class ProcessorService {

    /**
     * How far back the evidence on the page reaches. A window of messages, not of days: the point is to answer
     * "did the switch I just moved change anything", and that is answered by the last batches, whenever they ran.
     */
    private static final int EVIDENCE_WINDOW = 200;

    private final DetectorRegistry registry;
    private final ProcessorConfigRepository configs;
    private final ProcessingEventRepository events;
    private final FolderRepository folders;
    private final UiText text;

    public List<DetectorRegistry.DetectorView> views() {
        return registry.views();
    }

    /**
     * The size of the window {@link #evidence()} counts over, which the page quotes beside every count.
     */
    public int evidenceWindow() {
        return EVIDENCE_WINDOW;
    }

    /**
     * Match counts keyed by detector key; a key that is absent was never reached inside the window.
     */
    public Map<String, ProcessingEventRepository.Stat> evidence() {
        Map<String, ProcessingEventRepository.Stat> byKey = new LinkedHashMap<>();
        for (ProcessingEventRepository.Stat stat : events.stats(EVIDENCE_WINDOW)) {
            byKey.put(stat.refKey(), stat);
        }
        return byKey;
    }

    /**
     * The position of every stage that runs, keyed by detector key, in the order the pipeline walks them.
     * Stages that are switched off have no position, which is the difference the page has to show.
     */
    public Map<String, Integer> positions() {
        Map<String, Integer> positions = new LinkedHashMap<>();
        List<DetectorRegistry.Stage> stages = registry.pipeline();
        for (int index = 0; index < stages.size(); index++) {
            positions.put(stages.get(index).key(), index + 1);
        }
        return positions;
    }

    public Map<String, MessageRef> validate(ProcessorForm form) {
        Map<String, MessageRef> errors = new LinkedHashMap<>();
        if (form.getPriority() == null || form.getPriority() < 0) {
            errors.put("priority", MessageRef.of("field.processor.priorityNegative"));
        }
        if (form.getTargetFolderId() != null && folders.findById(form.getTargetFolderId()).isEmpty()) {
            errors.put("targetFolderId", MessageRef.of("field.processor.folderMissing"));
        }
        if (form.getParamsJson() != null && !form.getParamsJson().isBlank()
                && !Json.isValidObject(form.getParamsJson())) {
            errors.put("paramsJson", MessageRef.of("field.processor.paramsJson"));
        }
        return errors;
    }

    /**
     * Saves the settings a detector is able to read. The page hides the folder and the parameters of a stage
     * that uses neither, and an absent form field is not a request to clear the column behind it: the stored
     * value of a field this detector never opens is kept as it is.
     */
    public void update(String key, ProcessorForm form) {
        MailDetector detector = detector(key);
        ProcessorConfig stored = configs.findByKey(key).orElse(null);
        Long folder;
        if (detector.usesTargetFolder()) {
            folder = form.getTargetFolderId();
        } else {
            folder = stored == null ? null : stored.targetFolderId();
        }
        String params;
        if (detector.usesParams()) {
            params = form.getParamsJson() == null || form.getParamsJson().isBlank() ? "{}" : form.getParamsJson();
        } else {
            params = stored == null ? detector.defaultParamsJson() : stored.paramsJson();
        }
        if (stored == null) {
            configs.insert(key, form.getPriority(), params);
        }
        configs.update(key, form.isEnabled(), form.getPriority(), folder, form.isStopOnMatch(), params);
        // the pipeline is cached for the batch job, so the new settings have to reach it immediately
        registry.invalidate();
    }

    private MailDetector detector(String key) {
        return registry.all().stream()
                .filter(candidate -> candidate.key().equals(key))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        text.of("error.processor.unknown", key)));
    }
}
