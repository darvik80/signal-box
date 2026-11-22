package dev.cogitor.signal.batch;

import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.repository.MessageRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.listener.SkipListener;
import org.springframework.batch.core.scope.context.StepSynchronizationManager;

/**
 * Marks skipped messages {@code FAILED} with the error text, so a poisoned message stays visible in the UI
 * instead of silently disappearing from the queue.
 */
@Slf4j
@RequiredArgsConstructor
public class ProcessingFailureListener implements SkipListener<MailMessage, ProcessedMessage> {

    private static final int MAX_ERROR_LENGTH = 1000;

    private final MessageRepository messages;
    private final UiText text;

    @Override
    public void onSkipInRead(Throwable throwable) {
        log.warn("Unreadable item skipped (job execution {}): {}", jobExecutionId(), describe(throwable));
    }

    @Override
    public void onSkipInProcess(MailMessage item, Throwable throwable) {
        String error = describe(throwable);
        messages.markFailed(item.id(), error);
        log.warn("Message {} marked FAILED by job execution {}: {}", item.id(), jobExecutionId(), error);
    }

    @Override
    public void onSkipInWrite(ProcessedMessage item, Throwable throwable) {
        String error = describe(throwable);
        messages.markFailed(item.messageId(), error);
        log.warn("Message {} marked FAILED by job execution {}: {}", item.messageId(), jobExecutionId(), error);
    }

    /**
     * Correlation id for the log line. Available because the listener runs inside the step scope.
     */
    private static Object jobExecutionId() {
        var context = StepSynchronizationManager.getContext();
        return context == null ? "-" : context.getStepExecution().getJobExecutionId();
    }

    private String describe(Throwable throwable) {
        if (throwable == null) {
            return text.of("error.processing.unknown");
        }
        String message = throwable.getMessage();
        String description = message == null || message.isBlank()
                ? throwable.getClass().getSimpleName()
                : throwable.getClass().getSimpleName() + ": " + message;
        return description.length() <= MAX_ERROR_LENGTH ? description : description.substring(0, MAX_ERROR_LENGTH);
    }
}
