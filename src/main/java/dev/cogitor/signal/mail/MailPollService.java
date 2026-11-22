package dev.cogitor.signal.mail;

import dev.cogitor.signal.domain.MailAccount;
import jakarta.mail.MessagingException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.integration.mail.inbound.AbstractMailReceiver;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * On-demand fetch used by the "poll now" button; reuses the same receivers and ingest path as the
 * background flows.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MailPollService {

    private final MailReceiverFactory receivers;
    private final MailIngestService ingestService;

    public PollResult pollNow(MailAccount account) {
        int ingested = 0;
        int skipped = 0;
        List<String> errors = new ArrayList<>();
        for (String mailbox : account.mailboxes()) {
            AbstractMailReceiver receiver = account.isImap()
                    ? receivers.imap(account, mailbox)
                    : receivers.pop3(account);
            try {
                for (Object payload : receiver.receive()) {
                    if (ingestService.ingest(payload, account.id(), mailbox)) {
                        ingested++;
                    } else {
                        skipped++;
                    }
                }
            } catch (MessagingException | RuntimeException e) {
                String message = MailReceiverFactory.describe(e);
                log.warn("Manual poll failed for {} / {}: {}", account.name(), mailbox, message);
                errors.add(mailbox + ": " + message);
            } finally {
                // the receiver owns a store and (for IMAP) an idle scheduler; a manual poll must release both
                receiver.destroy();
            }
        }
        return new PollResult(ingested, skipped, List.copyOf(errors));
    }

    public record PollResult(int ingested, int skipped, List<String> errors) {
    }
}
