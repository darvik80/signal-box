package dev.cogitor.signal.detect;

import dev.cogitor.signal.domain.Detection;
import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.domain.MailRule;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * What the rules stage hands the pipeline for each rule it replays: the folder of that rule, and the triage the
 * rule named with it.
 */
class RuleDetectorTest {

    private final RuleCache rules = mock(RuleCache.class);
    private final RuleConditionEvaluator evaluator = mock(RuleConditionEvaluator.class);
    private final RuleDetector detector = new RuleDetector(rules, evaluator);

    @Test
    void carriesTheTriageOfEveryRuleThatMatched() {
        MailRule digest = rule(1, MailMessage.ReviewStatus.DONE, false);
        MailRule unsorted = rule(2, null, false);
        MailRule skipped = rule(3, MailMessage.ReviewStatus.ARCHIVED, false);
        when(rules.enabled()).thenReturn(List.of(digest, unsorted, skipped));
        when(evaluator.matches(any(MailRule.class), any())).thenReturn(true, true, false);

        List<Detection> detections = detector.detect(null, settings());

        assertThat(detections).extracting(Detection::label).containsExactly("RULE:1", "RULE:2");
        // a rule that names none leaves the message exactly as it found it, and the folder of a skipped rule is
        // not offered either: the triage travels with the assignment of the same match, never beside it
        assertThat(detections).extracting(Detection::reviewStatus)
                .containsExactly(MailMessage.ReviewStatus.DONE, null);
    }

    @Test
    void stopsReplayingRulesAfterOneThatOwnsThePipeline() {
        MailRule stopping = rule(1, MailMessage.ReviewStatus.IN_REVIEW, true);
        MailRule later = rule(2, MailMessage.ReviewStatus.DONE, false);
        when(rules.enabled()).thenReturn(List.of(stopping, later));
        when(evaluator.matches(any(MailRule.class), any())).thenReturn(true);

        assertThat(detector.detect(null, settings())).singleElement().satisfies(detection ->
                assertThat(detection.reviewStatus()).isEqualTo(MailMessage.ReviewStatus.IN_REVIEW));
        verify(evaluator, times(1)).matches(any(MailRule.class), any());
    }

    private static MailRule rule(long id, MailMessage.ReviewStatus reviewStatus, boolean stopOnMatch) {
        return MailRule.builder()
                .id(id)
                .name("rule " + id)
                .enabled(true)
                .priority((int) (10 * id))
                .matchMode(MailRule.MatchMode.ALL)
                .targetFolderId(100 + id)
                .stopOnMatch(stopOnMatch)
                .reviewStatus(reviewStatus)
                .conditions(List.of())
                .build();
    }

    private static DetectorSettings settings() {
        return new DetectorSettings(RuleDetector.KEY, true, 30, null, false, Map.of());
    }
}
