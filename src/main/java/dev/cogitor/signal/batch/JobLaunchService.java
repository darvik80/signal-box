package dev.cogitor.signal.batch;

import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.repository.MessageRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.InvalidJobParametersException;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobExecutionAlreadyRunningException;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.launch.JobRestartException;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.stereotype.Service;

import java.util.Set;

/**
 * Single entry point for starting {@link ProcessMailJobConfig#JOB_NAME}.
 *
 * <p>Runs are serialized here: the scheduled trigger, the "process now" button and the reprocess action all
 * go through the same guard, so SQLite never sees two classification jobs at once.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class JobLaunchService {

    public static final String PARAM_LAUNCH_ID = "launchId";

    private final JobOperator jobOperator;
    private final Job processMailJob;
    private final JobRepository jobRepository;
    private final MessageRepository messages;
    private final UiText text;

    public LaunchOutcome launchPending(String trigger) {
        return launch(null, null, trigger);
    }

    public LaunchOutcome launchForAccount(long accountId, String trigger) {
        return launch(accountId, null, trigger);
    }

    /**
     * @param accountId      optional restriction to one account
     * @param sinceMessageId optional lower bound for the reader
     * @param trigger        free-form marker stored in the job parameters ({@code schedule}, {@code ui})
     */
    public synchronized LaunchOutcome launch(Long accountId, Long sinceMessageId, String trigger) {
        Set<JobExecution> running = jobRepository.findRunningJobExecutions(ProcessMailJobConfig.JOB_NAME);
        if (!running.isEmpty()) {
            return new LaunchOutcome(false, text.of("flash.job.alreadyRunning"),
                    running.iterator().next().getId());
        }

        long pending = messages.countByState(MailMessage.State.RECEIVED);
        if (pending == 0) {
            return new LaunchOutcome(false, text.of("flash.job.nothingToProcess"), null);
        }

        JobParametersBuilder parameters = new JobParametersBuilder()
                .addLong(PARAM_LAUNCH_ID, System.currentTimeMillis())
                .addString(ProcessMailJobConfig.PARAM_TRIGGER, trigger);
        if (accountId != null) {
            parameters.addLong(ProcessMailJobConfig.PARAM_ACCOUNT_ID, accountId, false);
        }
        if (sinceMessageId != null) {
            parameters.addLong(ProcessMailJobConfig.PARAM_SINCE_MESSAGE_ID, sinceMessageId, false);
        }

        try {
            JobExecution execution = jobOperator.start(processMailJob, parameters.toJobParameters());
            log.info("Started {} execution {} ({} pending, trigger={})",
                    ProcessMailJobConfig.JOB_NAME, execution.getId(), pending, trigger);
            return new LaunchOutcome(true, text.of("flash.job.started", pending), execution.getId());
        } catch (JobExecutionAlreadyRunningException | JobRestartException
                 | JobInstanceAlreadyCompleteException e) {
            log.warn("Unable to start {}: {}", ProcessMailJobConfig.JOB_NAME, e.toString());
            return new LaunchOutcome(false, text.of("flash.job.startFailed", e.getMessage()), null);
        } catch (InvalidJobParametersException e) {
            log.error("Processing job failed to start", e);
            return new LaunchOutcome(false, text.of("flash.job.startFailed", e.getMessage()), null);
        }
    }

    public record LaunchOutcome(boolean started, String message, Long executionId) {
    }
}
