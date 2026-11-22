package dev.cogitor.signal.batch;

import dev.cogitor.signal.mail.StorageAuditService;
import dev.cogitor.signal.mail.StorageAuditService.AuditReport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.listener.StepExecutionListener;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Maintenance job: reconciles the EML files on disk with the message rows and removes leftovers.
 *
 * <p>Implemented as a batch job rather than a plain scheduled method so every run leaves a trace in the
 * job history, which is what the {@code /jobs} page reads.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
public class StorageAuditJobConfig {

    public static final String JOB_NAME = "storageAuditJob";
    public static final String STEP_NAME = "storageAuditStep";
    public static final String SUMMARY_KEY = "storageAudit.summary";

    @Bean
    public Job storageAuditJob(JobRepository jobRepository, Step storageAuditStep) {
        return new JobBuilder(JOB_NAME, jobRepository)
                .start(storageAuditStep)
                .build();
    }

    @Bean
    public Step storageAuditStep(JobRepository jobRepository, StorageAuditService auditService) {
        return new StepBuilder(STEP_NAME, jobRepository)
                .tasklet((contribution, chunkContext) -> {
                    AuditReport report = auditService.run();
                    StepExecution stepExecution = contribution.getStepExecution();
                    String summary = auditService.describe(report);
                    stepExecution.getExecutionContext().putString(SUMMARY_KEY, summary);
                    log.info("Storage audit of job execution {} finished: {}",
                            stepExecution.getJobExecutionId(), summary);
                    return RepeatStatus.FINISHED;
                })
                // The exit status is decorated in a listener rather than in the tasklet: the tasklet step
                // overwrites the exit status with the contribution's own status after the tasklet returns,
                // while a listener runs after that and its value is what the repository persists.
                .listener(new StepExecutionListener() {
                    @Override
                    public ExitStatus afterStep(StepExecution stepExecution) {
                        String summary = stepExecution.getExecutionContext().getString(SUMMARY_KEY);
                        return summary == null ? null : stepExecution.getExitStatus().addExitDescription(summary);
                    }
                })
                .build();
    }
}
