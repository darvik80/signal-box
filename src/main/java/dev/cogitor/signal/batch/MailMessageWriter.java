package dev.cogitor.signal.batch;

import dev.cogitor.signal.repository.MessageFolderRepository;
import dev.cogitor.signal.repository.MessageReportRepository;
import dev.cogitor.signal.repository.MessageRepository;
import dev.cogitor.signal.repository.ProcessingEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ItemWriter;

import java.time.Instant;

/**
 * Persists one processed chunk: message state, the triage a rule named, folder links, report answers and the
 * audit trail.
 *
 * <p>Folder links use {@code INSERT ... ON CONFLICT DO NOTHING}, so reprocessing the same message is safe.
 * Report answers are written through {@link MessageReportRepository#persist}, which replaces the values of the
 * reports the message belongs to and drops the reports it no longer matches - a failed extraction is passed
 * over so a temporary error does not empty a table an operator reads.
 */
@Slf4j
@RequiredArgsConstructor
public class MailMessageWriter implements ItemWriter<ProcessedMessage> {

    private final MessageRepository messages;
    private final MessageFolderRepository messageFolders;
    private final MessageReportRepository messageReports;
    private final ProcessingEventRepository events;

    @Override
    public void write(Chunk<? extends ProcessedMessage> chunk) {
        for (ProcessedMessage item : chunk) {
            messages.markProcessed(item.messageId(), item.jobExecutionId(), item.summary());
            if (item.reviewStatus() != null) {
                messages.applyRuleReviewStatus(item.messageId(), item.reviewStatus(), Instant.now());
            }
            messageFolders.assignAll(item.assignments());
            if (item.reports() != null) {
                messageReports.persist(item.messageId(), item.reports());
            }
            events.addAll(item.events());
        }
        if (log.isDebugEnabled() && !chunk.isEmpty()) {
            log.debug("Persisted {} message(s) for job execution {}: {}",
                    chunk.size(), chunk.getItems().getFirst().jobExecutionId(),
                    chunk.getItems().stream().map(ProcessedMessage::messageId).toList());
        }
    }
}
