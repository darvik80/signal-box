package dev.cogitor.signal.mail;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.integration.annotation.ServiceActivator;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.ErrorMessage;
import org.springframework.stereotype.Component;

/**
 * Safety net for ingest failures: the receiver itself already records poll errors on the account.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MailErrorHandler {

    static final String METRIC_POLL_ERRORS = "signalbox.poll.errors";

    private final MeterRegistry meterRegistry;

    @ServiceActivator(inputChannel = "errorChannel")
    public void handle(Message<?> message) {
        Throwable throwable = message instanceof ErrorMessage errorMessage ? errorMessage.getPayload() : null;
        meterRegistry.counter(METRIC_POLL_ERRORS).increment();
        log.warn("Mail integration error: {}", throwable == null ? message : throwable.toString());
        if (throwable != null && log.isDebugEnabled()) {
            log.debug("Mail integration error details", throwable);
        }
    }
}
