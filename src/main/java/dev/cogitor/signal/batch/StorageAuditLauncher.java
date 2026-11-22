package dev.cogitor.signal.batch;

import dev.cogitor.signal.i18n.UiText;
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
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

/**
 * Starts {@link StorageAuditJobConfig#JOB_NAME}. Kept apart from {@link JobLaunchService} because the
 * audit reads the disk rather than the queue and must not be blocked by an empty {@code RECEIVED} set.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StorageAuditLauncher {

    public static final String PARAM_LAUNCH_ID = "launchId";
    public static final String PARAM_TRIGGER = "trigger";

    private final JobOperator jobOperator;
    @Qualifier(StorageAuditJobConfig.JOB_NAME)
    private final Job storageAuditJob;
    private final JobRepository jobRepository;
    private final UiText text;

    public LaunchOutcome launch(String trigger) {
        if (!jobRepository.findRunningJobExecutions(StorageAuditJobConfig.JOB_NAME).isEmpty()) {
            return new LaunchOutcome(false, text.of("flash.audit.alreadyRunning"), null);
        }
        try {
            JobExecution execution = jobOperator.start(storageAuditJob, new JobParametersBuilder()
                    .addLong(PARAM_LAUNCH_ID, System.currentTimeMillis())
                    .addString(PARAM_TRIGGER, trigger)
                    .toJobParameters());
            log.info("Started {} execution {} (trigger={})",
                    StorageAuditJobConfig.JOB_NAME, execution.getId(), trigger);
            return new LaunchOutcome(true, text.of("flash.audit.started"), execution.getId());
        } catch (JobExecutionAlreadyRunningException | JobRestartException
                 | JobInstanceAlreadyCompleteException e) {
            log.warn("Unable to start {}: {}", StorageAuditJobConfig.JOB_NAME, e.toString());
            return new LaunchOutcome(false, text.of("flash.audit.startFailed", e.getMessage()), null);
        } catch (InvalidJobParametersException e) {
            log.error("Storage audit failed to start", e);
            return new LaunchOutcome(false, text.of("flash.audit.startFailed", e.getMessage()), null);
        }
    }

    public record LaunchOutcome(boolean started, String message, Long executionId) {
    }
}
