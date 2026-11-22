package dev.cogitor.signal.detect;

import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.repository.RuleRepository;
import dev.cogitor.signal.util.TtlCache;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * Short-lived snapshot of enabled rules so a batch chunk does not hit the database for every message.
 * Saving a rule from the UI invalidates the snapshot immediately.
 */
@Component
@RequiredArgsConstructor
public class RuleCache {

    private static final Duration TTL = Duration.ofSeconds(30);

    private final RuleRepository rules;
    private final TtlCache<List<MailRule>> cache = new TtlCache<>(TTL, this::load);

    public List<MailRule> enabled() {
        return cache.get();
    }

    public void invalidate() {
        cache.invalidate();
    }

    private List<MailRule> load() {
        return List.copyOf(rules.findEnabled());
    }
}
