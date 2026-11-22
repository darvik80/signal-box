package dev.cogitor.signal.scheduler;

import dev.cogitor.signal.batch.StorageAuditLauncher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Nightly storage audit. The cron expression and the on/off switch come from
 * {@code signalbox.storage-audit.*}; the run itself is a batch job so it shows up in {@code /jobs}.
 */
@Component
@ConditionalOnProperty(prefix = "signalbox.storage-audit", name = "enabled", havingValue = "true",
        matchIfMissing = true)
@Slf4j
@RequiredArgsConstructor
public class StorageAuditTrigger {

    private final StorageAuditLauncher launcher;

    @Scheduled(cron = "${signalbox.storage-audit.cron:0 30 3 * * *}")
    public void run() {
        StorageAuditLauncher.LaunchOutcome outcome = launcher.launch("schedule");
        if (!outcome.started()) {
            log.info("Scheduled storage audit skipped: {}", outcome.message());
        }
    }
}
