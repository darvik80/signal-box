package dev.cogitor.signal.mail;

import dev.cogitor.signal.repository.MailboxStateRepository;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.search.ComparisonTerm;
import jakarta.mail.search.ReceivedDateTerm;
import jakarta.mail.search.SearchTerm;
import lombok.RequiredArgsConstructor;
import org.springframework.integration.mail.inbound.SearchTermStrategy;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;

/**
 * IMAP search term that only asks the server for recent messages instead of the whole folder.
 * The first pass looks back {@code initialLookbackDays}; afterwards the term starts one day before
 * the last successful poll. Duplicates are removed by the ingest dedupe key, so an overlap is harmless.
 */
@RequiredArgsConstructor
public class IncrementalSearchStrategy implements SearchTermStrategy {

    private final long accountId;
    private final String mailbox;
    private final MailboxStateRepository mailboxStates;
    private final int initialLookbackDays;

    @Override
    public SearchTerm generateSearchTerm(Flags supportedFlags, Folder folder) {
        Instant lastPoll = mailboxStates.find(accountId, mailbox)
                .map(state -> state.lastPollAt())
                .orElse(null);
        Instant from = lastPoll == null
                ? Instant.now().minus(initialLookbackDays, ChronoUnit.DAYS)
                : lastPoll.minus(1, ChronoUnit.DAYS);
        return new ReceivedDateTerm(ComparisonTerm.GE, Date.from(from));
    }
}
