package dev.cogitor.signal.web;

import dev.cogitor.signal.detect.DetectorRegistry;
import dev.cogitor.signal.detect.MailDetector;
import dev.cogitor.signal.i18n.MessageRef;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.repository.FolderRepository;
import dev.cogitor.signal.repository.ProcessorConfigRepository;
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
 * {@link MailDetector} known to the application.
 */
@Service
@RequiredArgsConstructor
public class ProcessorService {

    private final DetectorRegistry registry;
    private final ProcessorConfigRepository configs;
    private final FolderRepository folders;
    private final UiText text;

    public List<DetectorRegistry.DetectorView> views() {
        return registry.views();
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

    public void update(String key, ProcessorForm form) {
        MailDetector detector = detector(key);
        if (configs.findByKey(key).isEmpty()) {
            configs.insert(key, form.getPriority(), form.getParamsJson());
        }
        configs.update(key, form.isEnabled(), form.getPriority(), form.getTargetFolderId(), form.isStopOnMatch(),
                form.getParamsJson() == null || form.getParamsJson().isBlank() ? "{}" : form.getParamsJson());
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
