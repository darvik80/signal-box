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
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Matches messages that carry attachments. Params: {@code minCount} (default 1),
 * {@code namePattern} (regex against the file name), {@code contentTypePrefix} (e.g. {@code application/pdf}).
 */
@Component
@RequiredArgsConstructor
public class AttachmentDetector implements MailDetector {

    private final UiText text;

    @Override
    public String key() {
        return "attachment";
    }

    @Override
    public String nameCode() {
        return "detector.attachment.name";
    }

    @Override
    public String descriptionCode() {
        return "detector.attachment.description";
    }

    @Override
    public String defaultParamsJson() {
        return "{\"minCount\": \"1\"}";
    }

    @Override
    public List<Detection> detect(MailContext context, DetectorSettings settings) {
        if (settings.targetFolderId() == null || context.attachments().isEmpty()) {
            return List.of();
        }
        int minCount = DetectorParams.intValue(settings.params(), "minCount", 1);
        if (context.attachments().size() < minCount) {
            return List.of();
        }
        String namePattern = DetectorParams.stringValue(settings.params(), "namePattern");
        String typePrefix = DetectorParams.stringValue(settings.params(), "contentTypePrefix");
        if (namePattern != null && !anyName(context, namePattern)) {
            return List.of();
        }
        if (typePrefix != null && !anyType(context, typePrefix)) {
            return List.of();
        }
        List<String> names = context.attachmentNames();
        String nameList = names.isEmpty() ? ""
                : text.of("reason.attachmentNames", String.join(", ", names));
        String reason = text.of("reason.attachments", String.valueOf(context.attachments().size()), nameList);
        return List.of(new Detection(settings.targetFolderId(), "DETECTOR:" + key(), reason, 1.0));
    }

    private static boolean anyName(MailContext context, String regex) {
        Pattern pattern = compile(regex);
        return pattern != null && context.attachmentNames().stream()
                .anyMatch(name -> pattern.matcher(name).find());
    }

    private static boolean anyType(MailContext context, String prefix) {
        String normalized = prefix.toLowerCase(Locale.ROOT);
        return context.attachments().stream()
                .anyMatch(attachment -> attachment.contentType() != null
                        && attachment.contentType().startsWith(normalized));
    }

    private static Pattern compile(String regex) {
        try {
            return Pattern.compile(regex, Pattern.CASE_INSENSITIVE);
        } catch (PatternSyntaxException e) {
            return null;
        }
    }
}
