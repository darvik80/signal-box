package dev.cogitor.signal.batch;

import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.repository.MessageFolderRepository.Assignment;
import dev.cogitor.signal.repository.MessageReportRepository.Extraction;
import dev.cogitor.signal.repository.ProcessingEventRepository.Event;

import java.util.List;

/**
 * Result of the detector pipeline for a single message: what the writer has to persist.
 *
 * @param summary     short human readable list of assignments, shown in the message list
 * @param reviewStatus the triage the first matching rule that names one decided on, {@code null} when no rule
 *                     did, which leaves the status of the message exactly as it is
 * @param assignments folder links to insert
 * @param events      detector/rule audit trail
 * @param reports     answers of the report templates the message belongs to; empty when it belongs to none,
 *                    {@code null} when extraction failed, which tells the writer to keep the stored answers
 */
public record ProcessedMessage(long messageId, long jobExecutionId, String summary,
                               MailMessage.ReviewStatus reviewStatus,
                               List<Assignment> assignments, List<Event> events,
                               List<Extraction> reports) {
}
