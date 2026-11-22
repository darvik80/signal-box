package dev.cogitor.signal.mail;

import dev.cogitor.signal.config.AppProperties;
import dev.cogitor.signal.detect.MailContext;
import dev.cogitor.signal.detect.MailContextFactory;
import dev.cogitor.signal.repository.MessageRepository;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.integration.annotation.ServiceActivator;
import org.springframework.messaging.Message;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;

/**
 * Durable ingest step: dedupe, write the {@code .eml} file, insert the message row with
 * {@code state = RECEIVED}. The batch job picks it up from there.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MailIngestService {

    static final String METRIC_RECEIVED = "signalbox.messages.received";
    static final String METRIC_DUPLICATE = "signalbox.messages.duplicate";
    static final String METRIC_REJECTED = "signalbox.messages.rejected";

    private final MessageRepository messages;
    private final EmlStore store;
    private final MailContextFactory contextFactory;
    private final AppProperties properties;
    private final MeterRegistry meterRegistry;

    @ServiceActivator(inputChannel = MailChannels.INGEST)
    public void onMessage(Message<?> message) {
        Object accountId = message.getHeaders().get(SignalHeaders.ACCOUNT_ID);
        Object mailbox = message.getHeaders().get(SignalHeaders.MAILBOX);
        if (!(accountId instanceof Long id)) {
            log.warn("Dropping mail message without account header");
            return;
        }
        ingest(message.getPayload(), id, mailbox instanceof String value ? value : "INBOX");
    }

    /**
     * @return {@code true} when the message was persisted, {@code false} for duplicates and rejects
     */
    public boolean ingest(Object payload, long accountId, String mailbox) {
        if (!(payload instanceof MimeMessage mime)) {
            log.warn("Dropping unsupported mail payload {} for account {}", payload.getClass(), accountId);
            return false;
        }
        byte[] raw = toBytes(mime);
        long maxBytes = properties.mail().maxMessageBytes();
        if (raw.length > maxBytes) {
            log.warn("Dropping message of {} bytes from account {} (limit {})", raw.length, accountId, maxBytes);
            meterRegistry.counter(METRIC_REJECTED).increment();
            return false;
        }
        String dedupeKey = sha256(raw);
        if (messages.dedupeExists(accountId, dedupeKey)) {
            meterRegistry.counter(METRIC_DUPLICATE).increment();
            return false;
        }

        MailContext context = parseQuietly(raw);
        Instant receivedAt = Instant.now();
        String relativePath = store.store(accountId, receivedAt, raw, dedupeKey);
        try {
            messages.insert(MessageRepository.NewMessage.builder()
                    .accountId(accountId)
                    .mailbox(mailbox)
                    .rfcMessageId(context == null ? null : context.header("message-id"))
                    .dedupeKey(dedupeKey)
                    .subject(context == null ? null : context.subject())
                    .fromAddr(context == null ? null : context.fromAddress())
                    .fromName(context == null ? null : context.fromName())
                    .toAddrs(context == null ? null : String.join(", ", context.to()))
                    .ccAddrs(context == null ? null : String.join(", ", context.cc()))
                    .sentAt(context == null ? null : context.sentAt())
                    .receivedAt(receivedAt)
                    .sizeBytes(raw.length)
                    .attachmentCount(context == null ? 0 : context.attachments().size())
                    .emlPath(relativePath)
                    .build());
            meterRegistry.counter(METRIC_RECEIVED).increment();
            log.debug("Ingested message {} from account {}", relativePath, accountId);
            return true;
        } catch (DataIntegrityViolationException e) {
            // concurrent poll of the same message: the file path is content addressed, so keep it
            log.debug("Duplicate message from account {} ignored", accountId);
            meterRegistry.counter(METRIC_DUPLICATE).increment();
            return false;
        } catch (RuntimeException e) {
            store.delete(relativePath);
            throw e;
        }
    }

    private MailContext parseQuietly(byte[] raw) {
        try {
            return contextFactory.create(raw, Instant.now());
        } catch (RuntimeException e) {
            // keep the message; the batch job will mark it FAILED and the UI will show the reason
            log.warn("Unable to parse ingested message: {}", e.getMessage());
            return null;
        }
    }

    private static byte[] toBytes(MimeMessage mime) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            mime.writeTo(out);
            return out.toByteArray();
        } catch (MessagingException | IOException e) {
            throw new MailProcessingException("Unable to serialize MIME message", e);
        }
    }

    static String sha256(byte[] payload) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
