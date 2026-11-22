package dev.cogitor.signal.mail;

import dev.cogitor.signal.config.AppProperties;
import dev.cogitor.signal.domain.MailAccount;
import dev.cogitor.signal.repository.AccountRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.integration.dsl.IntegrationFlow;
import org.springframework.integration.dsl.Pollers;
import org.springframework.integration.mail.inbound.ImapMailReceiver;
import org.springframework.integration.mail.inbound.Pop3MailReceiver;
import org.springframework.integration.mail.dsl.Mail;
import org.springframework.integration.dsl.context.IntegrationFlowContext;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registers one Spring Integration flow per account mailbox and rebuilds it when the account changes,
 * so configuration edits apply without an application restart.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MailFlowRegistrar {

    private final IntegrationFlowContext flowContext;
    private final AccountRepository accounts;
    private final MailReceiverFactory receivers;
    private final AppProperties properties;
    private final Map<Long, List<String>> flowIds = new ConcurrentHashMap<>();

    @EventListener(ApplicationReadyEvent.class)
    public void registerAll() {
        for (MailAccount account : accounts.findEnabled()) {
            try {
                register(account);
            } catch (RuntimeException e) {
                log.error("Unable to register mail flows for account {}", account.name(), e);
            }
        }
    }

    public synchronized void register(MailAccount account) {
        unregister(account.id());
        if (!account.enabled()) {
            return;
        }
        List<String> ids = new ArrayList<>();
        for (String mailbox : account.mailboxes()) {
            String flowId = "mail-%d-%s".formatted(account.id(), Integer.toHexString(mailbox.hashCode()));
            try {
                flowContext.registration(flow(account, mailbox)).id(flowId).autoStartup(true).register();
                ids.add(flowId);
                log.info("Polling {} mailbox '{}' every {}s", account.name(), mailbox, pollInterval(account));
            } catch (RuntimeException e) {
                log.error("Unable to register flow for account {} mailbox {}", account.name(), mailbox, e);
            }
        }
        flowIds.put(account.id(), ids);
    }

    public synchronized void unregister(long accountId) {
        List<String> ids = flowIds.remove(accountId);
        if (ids == null) {
            return;
        }
        for (String id : ids) {
            try {
                flowContext.remove(id);
            } catch (RuntimeException e) {
                log.warn("Unable to remove flow {}", id, e);
            }
        }
    }

    private IntegrationFlow flow(MailAccount account, String mailbox) {
        Duration interval = Duration.ofSeconds(pollInterval(account));
        if (account.isImap()) {
            ImapMailReceiver receiver = receivers.imap(account, mailbox);
            return IntegrationFlow
                    .from(Mail.imapInboundAdapter(receiver),
                            spec -> spec.autoStartup(true)
                                    .poller(Pollers.fixedDelay(interval)
                                            .maxMessagesPerPoll(account.readBatchSize())))
                    .enrichHeaders(headers -> headers
                            .header(SignalHeaders.ACCOUNT_ID, account.id())
                            .header(SignalHeaders.MAILBOX, mailbox))
                    .channel(MailChannels.INGEST)
                    .get();
        }
        Pop3MailReceiver receiver = receivers.pop3(account);
        return IntegrationFlow
                .from(Mail.pop3InboundAdapter(receiver),
                        spec -> spec.autoStartup(true)
                                .poller(Pollers.fixedDelay(interval)
                                        .maxMessagesPerPoll(account.readBatchSize())))
                .enrichHeaders(headers -> headers
                        .header(SignalHeaders.ACCOUNT_ID, account.id())
                        .header(SignalHeaders.MAILBOX, "INBOX"))
                .channel(MailChannels.INGEST)
                .get();
    }

    private int pollInterval(MailAccount account) {
        if (account.pollIntervalSec() > 0) {
            return account.pollIntervalSec();
        }
        return (int) Math.max(properties.mail().pollDefaultInterval().toSeconds(), 30);
    }
}
