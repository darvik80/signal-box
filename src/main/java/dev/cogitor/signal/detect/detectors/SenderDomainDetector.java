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

/**
 * Classifies by the sender domain. Params: {@code domains} (comma separated list) and
 * {@code mode} = {@code allow} (default, match listed domains) or {@code deny} (match everything else).
 */
@Component
@RequiredArgsConstructor
public class SenderDomainDetector implements MailDetector {

    private final UiText text;

    @Override
    public String key() {
        return "sender-domain";
    }

    @Override
    public String nameCode() {
        return "detector.senderDomain.name";
    }

    @Override
    public String descriptionCode() {
        return "detector.senderDomain.description";
    }

    @Override
    public String defaultParamsJson() {
        return "{\"domains\": \"\", \"mode\": \"allow\"}";
    }

    @Override
    public List<Detection> detect(MailContext context, DetectorSettings settings) {
        if (settings.targetFolderId() == null) {
            return List.of();
        }
        List<String> domains = DetectorParams.listValue(settings.params(), "domains");
        if (domains.isEmpty()) {
            return List.of();
        }
        String domain = context.fromDomain() == null ? "" : context.fromDomain().toLowerCase(Locale.ROOT);
        boolean deny = "deny".equalsIgnoreCase(DetectorParams.stringValue(settings.params(), "mode"));
        boolean listed = domains.stream().anyMatch(domain::endsWith);
        if (listed == deny) {
            return List.of();
        }
        String shown = domain.isEmpty() ? text.of("reason.senderDomainNone") : domain;
        String reason = text.of(deny ? "reason.senderDomainNotIn" : "reason.senderDomainIn", shown);
        return List.of(new Detection(settings.targetFolderId(), "DETECTOR:" + key(), reason, 1.0));
    }
}
