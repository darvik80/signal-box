package dev.cogitor.signal.web;

import dev.cogitor.signal.domain.MailAccount;
import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.repository.AccountRepository;
import dev.cogitor.signal.repository.MessageRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Aggregates the numbers shown on the dashboard.
 */
@Service
@RequiredArgsConstructor
public class DashboardService {

    private static final int RECENT_EXECUTIONS = 5;

    private final MessageRepository messages;
    private final AccountRepository accounts;
    private final FolderService folderService;
    private final JobsFacade jobs;

    public DashboardView load() {
        Map<MailMessage.State, Long> byState = new EnumMap<>(MailMessage.State.class);
        byState.putAll(messages.countGroupedByState());
        Map<MailMessage.ReviewStatus, Long> byReviewStatus = new EnumMap<>(MailMessage.ReviewStatus.class);
        byReviewStatus.putAll(messages.countGroupedByReviewStatus());
        List<MailAccount> failing = accounts.findAll().stream()
                .filter(account -> account.lastError() != null && !account.lastError().isBlank())
                .toList();
        long total = byState.values().stream().mapToLong(Long::longValue).sum();
        return new DashboardView(total, byState, byReviewStatus, folderService.findAll(), failing,
                jobs.recent(RECENT_EXECUTIONS));
    }

    public record DashboardView(long totalMessages,
                                Map<MailMessage.State, Long> byState,
                                Map<MailMessage.ReviewStatus, Long> byReviewStatus,
                                List<FolderService.FolderView> folders,
                                List<MailAccount> failingAccounts,
                                List<JobsFacade.ExecutionView> recentExecutions) {

        public long count(MailMessage.State state) {
            return byState.getOrDefault(state, 0L);
        }

        public long count(MailMessage.ReviewStatus status) {
            return byReviewStatus.getOrDefault(status, 0L);
        }
    }
}
