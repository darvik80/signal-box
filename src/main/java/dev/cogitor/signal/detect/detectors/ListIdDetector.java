package dev.cogitor.signal.detect.detectors;

import dev.cogitor.signal.detect.DetectorParams;
import dev.cogitor.signal.detect.DetectorSettings;
import dev.cogitor.signal.detect.MailContext;
import dev.cogitor.signal.detect.MailDetector;
import dev.cogitor.signal.domain.Detection;
import dev.cogitor.signal.i18n.UiText;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Detects mailing-list traffic by the {@code List-Id} header. Params: {@code pattern} (optional regex).
 */
@Component
@RequiredArgsConstructor
public class ListIdDetector implements MailDetector {

    private final UiText text;

    @Override
    public String key() {
        return "list-id";
    }

    @Override
    public String nameCode() {
        return "detector.listId.name";
    }

    @Override
    public String descriptionCode() {
        return "detector.listId.description";
    }

    @Override
    public String defaultParamsJson() {
        return "{\"pattern\": \"\"}";
    }

    @Override
    public List<Detection> detect(MailContext context, DetectorSettings settings) {
        if (settings.targetFolderId() == null) {
            return List.of();
        }
        String listId = context.listId();
        if (listId == null || listId.isBlank()) {
            return List.of();
        }
        String pattern = DetectorParams.stringValue(settings.params(), "pattern");
        if (pattern != null) {
            try {
                if (!Pattern.compile(pattern, Pattern.CASE_INSENSITIVE).matcher(listId).find()) {
                    return List.of();
                }
            } catch (PatternSyntaxException e) {
                return List.of();
            }
        }
        return List.of(new Detection(settings.targetFolderId(), "DETECTOR:" + key(),
                text.of("reason.listId", listId), 1.0));
    }
}
