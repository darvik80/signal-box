package dev.cogitor.signal.batch;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.listener.StepExecutionListener;
import org.springframework.batch.core.step.StepExecution;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Publishes the classification step to Micrometer: one timer per run and counters for the volumes the
 * step moved, so {@code /actuator/metrics} answers "how long does processing take" and "how much is skipped".
 */
@RequiredArgsConstructor
public class ProcessingMetrics implements StepExecutionListener {

    static final String DURATION = "signalbox.processing.duration";
    static final String READ = "signalbox.processing.read";
    static final String WRITTEN = "signalbox.processing.written";
    static final String SKIPPED = "signalbox.processing.skipped";

    private final MeterRegistry meterRegistry;
    private long startedAtNanos;

    @Override
    public void beforeStep(StepExecution stepExecution) {
        startedAtNanos = System.nanoTime();
    }

    @Override
    public ExitStatus afterStep(StepExecution stepExecution) {
        if (startedAtNanos != 0) {
            Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAtNanos);
            meterRegistry.timer(DURATION).record(elapsed.toNanos(), TimeUnit.NANOSECONDS);
        }
        meterRegistry.counter(READ).increment(stepExecution.getReadCount());
        meterRegistry.counter(WRITTEN).increment(stepExecution.getWriteCount());
        meterRegistry.counter(SKIPPED).increment(stepExecution.getSkipCount());
        return null;
    }
}
