package dev.cogitor.signal.detect;

import dev.cogitor.signal.repository.ProcessorConfigRepository;
import dev.cogitor.signal.repository.ProcessorConfigRepository.ProcessorConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Creates the missing {@code processor_config} rows on startup so every code detector becomes visible
 * (and toggleable) on the processors page.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProcessorBootstrap {

    private static final int PRIORITY_STEP = 10;

    private final DetectorRegistry registry;
    private final ProcessorConfigRepository configs;

    @EventListener(ApplicationReadyEvent.class)
    public void registerMissingDetectors() {
        List<ProcessorConfig> existing = configs.findAll();
        Set<String> known = new HashSet<>();
        int priority = 0;
        for (ProcessorConfig config : existing) {
            known.add(config.key());
            priority = Math.max(priority, config.priority());
        }
        // bean order is not stable, so sort the keys to give a fresh database a predictable pipeline order
        for (MailDetector detector : registry.all().stream()
                .sorted(Comparator.comparing(MailDetector::key))
                .toList()) {
            if (!known.add(detector.key())) {
                continue;
            }
            priority += PRIORITY_STEP;
            configs.insert(detector.key(), priority, detector.defaultParamsJson());
            log.info("Registered detector '{}' with priority {}", detector.key(), priority);
        }
        if (known.size() > existing.size()) {
            registry.invalidate();
        }
    }
}
