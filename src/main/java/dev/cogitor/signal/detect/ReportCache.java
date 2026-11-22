package dev.cogitor.signal.detect;

import dev.cogitor.signal.domain.ReportDefinition;
import dev.cogitor.signal.repository.ReportRepository;
import dev.cogitor.signal.util.TtlCache;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * Short-lived snapshot of the enabled report templates so a batch chunk does not hit the database for every
 * message. Saving a template from the UI or the MCP endpoint invalidates the snapshot immediately.
 */
@Component
@RequiredArgsConstructor
public class ReportCache {

    private static final Duration TTL = Duration.ofSeconds(30);

    private final ReportRepository reports;
    private final TtlCache<List<ReportDefinition>> cache = new TtlCache<>(TTL, this::load);

    public List<ReportDefinition> enabled() {
        return cache.get();
    }

    public void invalidate() {
        cache.invalidate();
    }

    private List<ReportDefinition> load() {
        return List.copyOf(reports.findEnabled());
    }
}
