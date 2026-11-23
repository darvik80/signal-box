package dev.cogitor.signal.detect;

import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.repository.ProcessorConfigRepository;
import dev.cogitor.signal.repository.ProcessorConfigRepository.ProcessorConfig;
import dev.cogitor.signal.util.Json;
import dev.cogitor.signal.util.TtlCache;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Joins the {@link MailDetector} beans with their {@code processor_config} rows.
 *
 * <p>A detector without a row is treated as disabled until {@link ProcessorBootstrap} creates one,
 * so a newly written detector never changes classification without an explicit opt-in from the UI.
 *
 * <p>The pipeline is the same for every message of a batch, so it is served from a {@link TtlCache};
 * {@link #invalidate()} keeps the processors page reactive. The UI views are never cached because they
 * have to show the stored params of an unsaved edit attempt.
 */
@Slf4j
@Component
public class DetectorRegistry {

    private static final Duration PIPELINE_TTL = Duration.ofSeconds(30);

    private final List<MailDetector> detectors;
    private final ProcessorConfigRepository configs;
    private final UiText text;
    private final TtlCache<List<Stage>> pipeline = new TtlCache<>(PIPELINE_TTL, this::stages);

    public DetectorRegistry(List<MailDetector> detectors, ProcessorConfigRepository configs, UiText text) {
        this.detectors = List.copyOf(detectors);
        this.configs = configs;
        this.text = text;
    }

    /**
     * All detectors known to the application, regardless of their configuration.
     */
    public List<MailDetector> all() {
        return detectors;
    }

    /**
     * Enabled detectors in execution order.
     */
    public List<Stage> pipeline() {
        return pipeline.get();
    }

    /**
     * Drops the cached pipeline after a {@code processor_config} write.
     */
    public void invalidate() {
        pipeline.invalidate();
    }

    private List<Stage> stages() {
        Map<String, ProcessorConfig> byKey = configsByKey();
        List<Stage> stages = new ArrayList<>(detectors.size());
        for (MailDetector detector : detectors) {
            ProcessorConfig config = byKey.get(detector.key());
            if (config == null || !config.enabled()) {
                continue;
            }
            stages.add(new Stage(detector, settingsOf(detector, config)));
        }
        stages.sort(Comparator.comparingInt((Stage stage) -> stage.settings().priority())
                .thenComparing(stage -> stage.detector().key()));
        return List.copyOf(stages);
    }

    /**
     * Everything the processors page needs, including detectors that are not configured yet.
     */
    public List<DetectorView> views() {
        Map<String, ProcessorConfig> byKey = configsByKey();
        List<DetectorView> views = new ArrayList<>(detectors.size());
        for (MailDetector detector : detectors) {
            ProcessorConfig config = byKey.get(detector.key());
            DetectorSettings settings = config == null
                    ? new DetectorSettings(detector.key(), false, Integer.MAX_VALUE, null, false, Map.of())
                    : settingsOf(detector, config);
            views.add(new DetectorView(
                    detector.key(),
                    resolve(detector.nameCode()),
                    resolve(detector.descriptionCode()),
                    noticeOf(detector, settings),
                    detector.defaultParamsJson(),
                    config != null,
                    detector.usesTargetFolder(),
                    detector.usesParams(),
                    settings,
                    config == null ? detector.defaultParamsJson() : config.paramsJson()));
        }
        views.sort(Comparator.comparingInt((DetectorView view) -> view.settings().priority())
                .thenComparing(DetectorView::key));
        return views;
    }

    /**
     * Detector labels are message codes; an empty code means "no description".
     */
    private String resolve(String code) {
        return code == null || code.isBlank() ? "" : text.of(code);
    }

    /**
     * The one configuration mistake that turns an enabled detector into a silent no-op: it files its matches
     * into the default folder of its settings and no folder is chosen. Reported as wording the page and the
     * tools can show, because a pipeline of such detectors sorts nothing and looks healthy while it does.
     */
    private String noticeOf(MailDetector detector, DetectorSettings settings) {
        boolean inert = detector.usesTargetFolder() && settings.enabled() && settings.targetFolderId() == null;
        return inert ? text.of("detector.notice.noTargetFolder") : "";
    }

    private Map<String, ProcessorConfig> configsByKey() {
        Map<String, ProcessorConfig> byKey = new LinkedHashMap<>();
        for (ProcessorConfig config : configs.findAll()) {
            byKey.put(config.key(), config);
        }
        return byKey;
    }

    private static DetectorSettings settingsOf(MailDetector detector, ProcessorConfig config) {
        return new DetectorSettings(
                detector.key(),
                config.enabled(),
                config.priority(),
                config.targetFolderId(),
                config.stopOnMatch(),
                paramsOf(config));
    }

    /**
     * A row with hand-edited, invalid JSON must not break classification for every message: the detector
     * falls back to its defaults and the problem is logged.
     */
    private static Map<String, String> paramsOf(ProcessorConfig config) {
        try {
            return Json.stringMap(config.paramsJson());
        } catch (IllegalArgumentException e) {
            log.warn("Processor '{}' has an invalid params JSON, using empty params: {}",
                    config.key(), e.getMessage());
            return Map.of();
        }
    }

    /**
     * A detector bound to its effective settings.
     */
    public record Stage(MailDetector detector, DetectorSettings settings) {

        public String key() {
            return detector.key();
        }
    }

    public record DetectorView(String key, String displayName, String description, String notice,
                               String defaultParamsJson, boolean configured, boolean usesTargetFolder,
                               boolean usesParams, DetectorSettings settings, String paramsJson) {

        public boolean enabled() {
            return settings.enabled();
        }

        public Long targetFolderId() {
            return settings.targetFolderId();
        }

        /**
         * Whether this page has anything to configure. A stage that files into no folder and reads no params
         * is set up where its own conditions live - the rules engine, configured on the Rules page - and only
         * its switch and its place in the pipeline are edited here.
         */
        public boolean configuredHere() {
            return usesTargetFolder || usesParams;
        }
    }
}
