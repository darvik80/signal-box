package dev.cogitor.signal.detect;

import dev.cogitor.signal.domain.Detection;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.repository.ProcessorConfigRepository;
import dev.cogitor.signal.repository.ProcessorConfigRepository.ProcessorConfig;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.StaticMessageSource;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The registry joins detector beans with {@code processor_config} rows: order, on/off and per-detector params.
 */
class DetectorRegistryTest {

    private static final String PARAMS = "{\"domains\":\"example.org\",\"stop\":true}";

    private final ProcessorConfigRepository configs = mock(ProcessorConfigRepository.class);

    private final StaticMessageSource messages = new StaticMessageSource();

    private final UiText text = new UiText(messages);

    @Test
    void ordersEnabledDetectorsByPriority() {
        given(config("second", true, 10), config("first", true, 5));

        DetectorRegistry registry = registry(detector("first"), detector("second"), detector("third"));

        assertThat(registry.pipeline()).extracting(DetectorRegistry.Stage::key)
                .containsExactly("first", "second");
    }

    @Test
    void breaksPriorityTiesByKey() {
        given(config("b", true, 10), config("a", true, 10));

        DetectorRegistry registry = registry(detector("b"), detector("a"));

        assertThat(registry.pipeline()).extracting(DetectorRegistry.Stage::key).containsExactly("a", "b");
    }

    @Test
    void excludesDisabledAndUnconfiguredDetectors() {
        given(config("enabled", true, 10), config("disabled", false, 20));

        DetectorRegistry registry = registry(detector("enabled"), detector("disabled"), detector("unconfigured"));

        assertThat(registry.pipeline()).extracting(DetectorRegistry.Stage::key).containsExactly("enabled");
        assertThat(registry.all()).extracting(MailDetector::key)
                .containsExactly("enabled", "disabled", "unconfigured");
    }

    @Test
    void resolvesSettingsFromTheConfigRow() {
        ProcessorConfig row = new ProcessorConfig(3, "detector", true, 40, 99L, true, PARAMS,
                Instant.parse("2026-03-04T10:00:00Z"));
        given(row);

        DetectorSettings settings = registry(detector("detector")).pipeline().getFirst().settings();

        assertThat(settings.enabled()).isTrue();
        assertThat(settings.priority()).isEqualTo(40);
        assertThat(settings.targetFolderId()).isEqualTo(99L);
        assertThat(settings.stopOnMatch()).isTrue();
        assertThat(settings.params()).containsEntry("domains", "example.org").containsEntry("stop", "true");
    }

    @Test
    void viewsIncludeUnconfiguredDetectorsWithTheirDefaults() {
        given(config("configured", true, 10));

        List<DetectorRegistry.DetectorView> views = registry(detector("configured"), detector("unknown")).views();

        assertThat(views).extracting(DetectorRegistry.DetectorView::key)
                .containsExactly("configured", "unknown");
        DetectorRegistry.DetectorView unknown = views.get(1);
        assertThat(unknown.configured()).isFalse();
        assertThat(unknown.enabled()).isFalse();
        assertThat(unknown.settings().priority()).isEqualTo(Integer.MAX_VALUE);
        assertThat(unknown.paramsJson()).isEqualTo("{\"default\":1}");
    }

    @Test
    void viewsExposeTheStoredParamsForConfiguredDetectors() {
        given(new ProcessorConfig(1, "detector", true, 10, null, false, PARAMS, null));

        DetectorRegistry.DetectorView view = registry(detector("detector")).views().getFirst();

        assertThat(view.configured()).isTrue();
        assertThat(view.enabled()).isTrue();
        assertThat(view.paramsJson()).isEqualTo(PARAMS);
        assertThat(view.targetFolderId()).isNull();
    }

    @Test
    void toleratesBrokenParamsJson() {
        given(new ProcessorConfig(1, "detector", true, 10, null, false, "{not json", null));

        DetectorRegistry registry = registry(detector("detector"));

        assertThat(registry.pipeline()).hasSize(1);
        assertThat(registry.pipeline().getFirst().settings().params()).isEmpty();
    }

    @Test
    void viewsResolveDetectorLabelsFromTheMessageSource() {
        messages.addMessage("attachment", LocaleContextHolder.getLocale(), "Has attachments");
        given(config("attachment", true, 10));

        DetectorRegistry.DetectorView view = registry(detector("attachment")).views().getFirst();

        assertThat(view.displayName()).isEqualTo("Has attachments");
        assertThat(view.description()).isEmpty();
    }

    /**
     * The mistake this report exists for: a pipeline of enabled detectors that each file their matches into a
     * folder nobody chose sorts nothing, while every row of the page still reads active.
     */
    @Test
    void noticesAnEnabledDetectorWithNoFolderToClassifyInto() {
        messages.addMessage("detector.notice.noTargetFolder", LocaleContextHolder.getLocale(),
                "Enabled but classifies nothing");
        given(new ProcessorConfig(1, "attachment", true, 10, null, false, "{}", null),
                new ProcessorConfig(2, "attachment-set", true, 20, 42L, false, "{}", null),
                new ProcessorConfig(3, "rules", true, 5, null, false, "{}", null),
                new ProcessorConfig(4, "attachment-off", false, 30, null, false, "{}", null));

        List<DetectorRegistry.DetectorView> views = registry(detector("attachment"),
                detector("attachment-set"), ruleDetector("rules"), detector("attachment-off")).views();

        assertThat(viewOf(views, "attachment").notice()).isEqualTo("Enabled but classifies nothing");
        assertThat(viewOf(views, "attachment-set").notice()).isEmpty();
        assertThat(viewOf(views, "attachment-off").notice()).isEmpty();
        // a rule carries the folder of its own match, so no folder on the detector means nothing here
        assertThat(viewOf(views, "rules").notice()).isEmpty();
    }

    /**
     * The split the page is built on: a stage that reads neither a folder nor parameters is set up where its own
     * entries live, so this page has nothing to offer it but the switch and the position.
     */
    @Test
    void separatesStagesConfiguredHereFromTheOnesConfiguredElsewhere() {
        given(config("attachment", true, 10),
                new ProcessorConfig(2, "rules", true, 20, null, false, "{}", null));

        List<DetectorRegistry.DetectorView> views = registry(detector("attachment"), ruleDetector("rules")).views();

        assertThat(viewOf(views, "attachment").configuredHere()).isTrue();
        assertThat(viewOf(views, "rules").configuredHere()).isFalse();
    }

    @Test
    void pipelineIsReadOnceUntilTheConfigurationChanges() {
        given(config("first", true, 10));
        DetectorRegistry registry = registry(detector("first"));

        assertThat(registry.pipeline()).hasSize(1);
        assertThat(registry.pipeline()).hasSize(1);
        verify(configs, times(1)).findAll();

        // the processors page saves a row, and the next batch must see it without waiting for the TTL
        registry.invalidate();

        assertThat(registry.pipeline()).hasSize(1);
        verify(configs, times(2)).findAll();
    }

    @Test
    void viewsAlwaysReadTheDatabase() {
        given(config("first", true, 10));
        DetectorRegistry registry = registry(detector("first"));

        registry.pipeline();
        registry.views();

        verify(configs, times(2)).findAll();
    }

    private void given(ProcessorConfig... rows) {
        when(configs.findAll()).thenReturn(List.of(rows));
    }

    private DetectorRegistry registry(MailDetector... detectors) {
        return new DetectorRegistry(List.of(detectors), configs, text);
    }

    private static ProcessorConfig config(String key, boolean enabled, int priority) {
        return new ProcessorConfig(key.hashCode(), key, enabled, priority, null, false, "{}", null);
    }

    private static DetectorRegistry.DetectorView viewOf(List<DetectorRegistry.DetectorView> views, String key) {
        return views.stream().filter(view -> view.key().equals(key)).findFirst().orElseThrow();
    }

    private static MailDetector detector(String key) {
        return detector(key, true);
    }

    /**
     * A detector that files its matches into the folder of its settings - the shape of every code detector.
     */
    private static MailDetector detector(String key, boolean usesTargetFolder) {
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
            public String defaultParamsJson() {
                return "{\"default\":1}";
            }

            @Override
            public boolean usesTargetFolder() {
                return usesTargetFolder;
            }

            @Override
            public List<Detection> detect(MailContext context, DetectorSettings settings) {
                return List.of();
            }
        };
    }

    /**
     * The rules detector of the production code, so the exception it makes is the real one and not a copy.
     */
    private static MailDetector ruleDetector(String key) {
        return new RuleDetector(mock(RuleCache.class), mock(RuleConditionEvaluator.class)) {
            @Override
            public String key() {
                return key;
            }
        };
    }
}
