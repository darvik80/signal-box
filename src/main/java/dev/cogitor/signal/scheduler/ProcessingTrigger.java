package dev.cogitor.signal.scheduler;

import dev.cogitor.signal.batch.JobLaunchService;
import dev.cogitor.signal.batch.JobLaunchService.LaunchOutcome;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically drains the {@code RECEIVED} queue. The job itself is cheap to skip when the queue is empty
 * ({@code COUNT(*)} on an indexed state column), so the interval can stay short.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProcessingTrigger {

    private final JobLaunchService launchService;

    @Scheduled(fixedDelayString = "${signalbox.processing.trigger-interval:60s}",
            initialDelayString = "${signalbox.processing.trigger-interval:60s}")
    public void drainQueue() {
        LaunchOutcome outcome = launchService.launchPending("schedule");
        if (outcome.started()) {
            log.debug("{}", outcome.message());
        }
    }
}
