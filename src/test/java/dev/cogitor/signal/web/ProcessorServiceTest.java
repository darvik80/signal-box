package dev.cogitor.signal.web;

import dev.cogitor.signal.detect.DetectorRegistry;
import dev.cogitor.signal.detect.DetectorSettings;
import dev.cogitor.signal.detect.MailContext;
import dev.cogitor.signal.detect.MailDetector;
import dev.cogitor.signal.detect.RuleCache;
import dev.cogitor.signal.detect.RuleConditionEvaluator;
import dev.cogitor.signal.detect.RuleDetector;
import dev.cogitor.signal.domain.Detection;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.repository.FolderRepository;
import dev.cogitor.signal.repository.ProcessingEventRepository;
import dev.cogitor.signal.repository.ProcessorConfigRepository;
import dev.cogitor.signal.repository.ProcessorConfigRepository.ProcessorConfig;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * What the processors page writes, and what it gets back for the evidence it shows.
 *
 * <p>The page hides the folder and the parameters of a stage that cannot read them, so a saved form carries no
 * value for those columns. Absent must not become cleared: the settings a stage never opens are none of this
 * page's business, and wiping them would make a row of the Rules engine look edited when nothing was edited.
 */
class ProcessorServiceTest {

    private static final String STORED_PARAMS = "{\"domains\":\"example.org\"}";

    private final UiText text = new UiText(new StaticMessageSource());
    private final ProcessorConfigRepository configs = mock(ProcessorConfigRepository.class);
    private final ProcessingEventRepository events = mock(ProcessingEventRepository.class);
    private final DetectorRegistry registry = new DetectorRegistry(
            List.of(new RuleDetector(mock(RuleCache.class), mock(RuleConditionEvaluator.class)), detector()),
            configs, text);
    private final ProcessorService service = new ProcessorService(registry, configs, events,
            mock(FolderRepository.class), text);

    @Test
    void keepsTheColumnsAStageCannotRead() {
        stored(new ProcessorConfig(1, RuleDetector.KEY, true, 10, 42L, false, STORED_PARAMS, Instant.now()));

        service.update(RuleDetector.KEY, form(20, true));

        verify(configs).update(RuleDetector.KEY, true, 20, 42L, true, STORED_PARAMS);
    }

    @Test
    void writesTheFieldsAStageDoesRead() {
        stored(new ProcessorConfig(2, "attachment", true, 30, 42L, false, STORED_PARAMS, Instant.now()));

        service.update("attachment", form(40, false));

        // the folder picker belongs to this card, so an empty select means clearing it, and so does an empty box
        verify(configs).update("attachment", true, 40, null, false, "{}");
    }

    @Test
    void positionsFollowThePipelineAndSkipStagesThatDoNotRun() {
        when(configs.findAll()).thenReturn(List.of(
                new ProcessorConfig(1, RuleDetector.KEY, true, 10, null, false, "{}", null),
                new ProcessorConfig(2, "attachment", false, 5, null, false, "{}", null)));

        assertThat(service.positions()).containsExactly(Map.entry(RuleDetector.KEY, 1));
    }

    @Test
    void evidenceIsKeyedByStageSoThePageCanLookItUp() {
        when(events.stats(anyInt())).thenReturn(List.of(new ProcessingEventRepository.Stat("attachment", 180, 12)));

        assertThat(service.evidence()).containsOnlyKeys("attachment");
        assertThat(service.evidence().get("attachment").matched()).isEqualTo(12);
        assertThat(service.evidenceWindow()).isPositive();
    }

    private void stored(ProcessorConfig row) {
        when(configs.findByKey(row.key())).thenReturn(Optional.of(row));
    }

    /**
     * The form a card posts: a folder and a parameter box it does not show come back as the defaults of the
     * binding target, which is why saving must not read them as instructions.
     */
    private static ProcessorForm form(int priority, boolean stopOnMatch) {
        ProcessorForm form = new ProcessorForm();
        form.setEnabled(true);
        form.setPriority(priority);
        form.setStopOnMatch(stopOnMatch);
        form.setParamsJson("{}");
        return form;
    }

    private static MailDetector detector() {
        return new MailDetector() {
            @Override
            public String key() {
                return "attachment";
            }

            @Override
            public String nameCode() {
                return "attachment";
            }

            @Override
            public List<Detection> detect(MailContext context, DetectorSettings settings) {
                return List.of();
            }
        };
    }
}
