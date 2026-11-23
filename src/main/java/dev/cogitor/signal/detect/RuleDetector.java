package dev.cogitor.signal.detect;

import dev.cogitor.signal.domain.Detection;
import dev.cogitor.signal.domain.MailRule;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * The "rules" detector: replays UI-configured rules in priority order. Every matching rule adds its
 * target folder, so one message may land in several folders, and carries the triage the rule names - if any -
 * with that folder, because the rule that decided what the message is has already read what it says.
 */
@Component
@RequiredArgsConstructor
public class RuleDetector implements MailDetector {

    public static final String KEY = "rules";

    private final RuleCache ruleCache;
    private final RuleConditionEvaluator evaluator;

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String nameCode() {
        return "detector.uiRules.name";
    }

    @Override
    public String descriptionCode() {
        return "detector.uiRules.description";
    }

    /**
     * Every rule names the folder of its own match, so the detector works with no default folder set.
     */
    @Override
    public boolean usesTargetFolder() {
        return false;
    }

    /**
     * The rules and their conditions live in their own tables; this stage reads nothing but the order it runs in.
     */
    @Override
    public boolean usesParams() {
        return false;
    }

    @Override
    public List<Detection> detect(MailContext context, DetectorSettings settings) {
        List<Detection> detections = new ArrayList<>();
        for (MailRule rule : ruleCache.enabled()) {
            if (!evaluator.matches(rule, context)) {
                continue;
            }
            detections.add(new Detection(rule.targetFolderId(), "RULE:" + rule.id(),
                    rule.name(), 1.0, rule.reviewStatus()));
            if (rule.stopOnMatch()) {
                break;
            }
        }
        return detections;
    }
}
