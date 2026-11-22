package dev.cogitor.signal.web;

import dev.cogitor.signal.batch.ProcessMailJobConfig;
import dev.cogitor.signal.batch.StorageAuditJobConfig;
import dev.cogitor.signal.i18n.UiText;
import lombok.RequiredArgsConstructor;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.parameters.JobParameter;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Read-only view of the batch history for the {@code /jobs} pages.
 */
@Service
@RequiredArgsConstructor
public class JobsFacade {

    private static final int DEFAULT_LIMIT = 25;

    /**
     * Both jobs share one history table and one page; the job name is a column.
     */
    private static final List<String> JOB_NAMES =
            List.of(ProcessMailJobConfig.JOB_NAME, StorageAuditJobConfig.JOB_NAME);

    private final JobRepository jobRepository;
    private final UiText text;

    public List<ExecutionView> recent(int limit) {
        int count = limit < 1 ? DEFAULT_LIMIT : Math.min(limit, 200);
        List<ExecutionView> views = new ArrayList<>();
        for (String jobName : JOB_NAMES) {
            for (JobInstance instance : jobRepository.getJobInstances(jobName, 0, count)) {
                List<JobExecution> executions = jobRepository.getJobExecutions(instance);
                if (executions.isEmpty()) {
                    continue;
                }
                views.add(toView(executions.getLast(), jobName));
            }
        }
        views.sort(Comparator.comparing(JobsFacade::sortKey).reversed());
        return views.size() > count ? views.subList(0, count) : views;
    }

    /**
     * Newest first; runs without a create time fall back to id order.
     */
    private static LocalDateTime sortKey(ExecutionView view) {
        return view.createdAt() != null ? view.createdAt() : LocalDateTime.MIN.plusSeconds(view.id());
    }

    public ExecutionDetail detail(long executionId) {
        JobExecution execution = jobRepository.getJobExecution(executionId);
        if (execution == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, text.of("error.job.notFound", executionId));
        }
        List<StepView> steps = new ArrayList<>();
        for (StepExecution step : execution.getStepExecutions()) {
            steps.add(new StepView(step.getStepName(), step.getStatus().name(), step.getReadCount(),
                    step.getWriteCount(), step.getCommitCount(), step.getRollbackCount(), step.getSkipCount(),
                    step.getReadSkipCount(), step.getProcessSkipCount(), step.getWriteSkipCount(),
                    step.getStartTime(), step.getEndTime(), step.getExitStatus().getExitDescription()));
        }
        List<String> failures = execution.getAllFailureExceptions().stream()
                .map(throwable -> throwable.getClass().getSimpleName() + ": " + throwable.getMessage())
                .toList();
        List<ParameterView> parameters = new ArrayList<>();
        for (JobParameter<?> parameter : execution.getJobParameters().parameters()) {
            parameters.add(new ParameterView(parameter.name(), String.valueOf(parameter.value()),
                    parameter.identifying()));
        }
        return new ExecutionDetail(toView(execution, execution.getJobInstance().getJobName()), steps, parameters,
                failures, execution.getExitStatus().getExitCode(), execution.getExitStatus().getExitDescription());
    }

    private static ExecutionView toView(JobExecution execution, String jobName) {
        return new ExecutionView(
                jobName,
                execution.getId(),
                execution.getJobInstanceId(),
                execution.getStatus().name(),
                execution.getStartTime(),
                execution.getEndTime(),
                execution.getCreateTime(),
                duration(execution.getStartTime(), execution.getEndTime()),
                execution.getExitStatus().getExitCode());
    }

    private static String duration(LocalDateTime start, LocalDateTime end) {
        if (start == null) {
            return "";
        }
        Duration duration = Duration.between(start, end == null ? LocalDateTime.now() : end);
        if (duration.toSeconds() < 60) {
            return duration.toSeconds() + "s";
        }
        return "%dm %02ds".formatted(duration.toMinutes(), duration.toSecondsPart());
    }

    public record ExecutionView(String jobName, long id, long instanceId, String status, LocalDateTime startedAt,
                                LocalDateTime endedAt, LocalDateTime createdAt, String duration, String exitCode) {
    }

    public record StepView(String name, String status, long readCount, long writeCount, long commitCount,
                           long rollbackCount, long skipCount, long readSkips, long processSkips, long writeSkips,
                           LocalDateTime startedAt, LocalDateTime endedAt, String exitDescription) {
    }

    public record ParameterView(String name, String value, boolean identifying) {
    }

    public record ExecutionDetail(ExecutionView execution, List<StepView> steps, List<ParameterView> parameters,
                                  List<String> failures, String exitCode, String exitDescription) {
    }
}
