package dev.cogitor.signal.batch;

import dev.cogitor.signal.config.AppProperties;
import dev.cogitor.signal.config.BatchRuntimeHints;
import dev.cogitor.signal.detect.DetectorRegistry;
import dev.cogitor.signal.detect.FolderCache;
import dev.cogitor.signal.detect.MailContextFactory;
import dev.cogitor.signal.detect.ReportExtractor;
import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.mail.EmlStore;
import dev.cogitor.signal.mail.MailProcessingException;
import dev.cogitor.signal.repository.MessageFolderRepository;
import dev.cogitor.signal.repository.MessageReportRepository;
import dev.cogitor.signal.repository.MessageRepository;
import dev.cogitor.signal.repository.ProcessingEventRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportRuntimeHints;
import org.springframework.batch.core.configuration.annotation.StepScope;

/**
 * The classification job: reads the {@code RECEIVED} queue, runs the detector pipeline and writes the
 * resulting folders. Faults are skipped and reported per message instead of failing the job.
 */
@Configuration(proxyBeanMethods = false)
@ImportRuntimeHints(BatchRuntimeHints.class)
public class ProcessMailJobConfig {

    public static final String JOB_NAME = "processMailJob";
    public static final String STEP_NAME = "processMessagesStep";

    public static final String PARAM_ACCOUNT_ID = "accountId";
    public static final String PARAM_SINCE_MESSAGE_ID = "sinceMessageId";
    public static final String PARAM_TRIGGER = "trigger";

    @Bean
    public Job processMailJob(JobRepository jobRepository, Step processMessagesStep) {
        // No JobParametersIncrementer on purpose: JobOperator#start would switch to startNextInstance
        // and drop the explicit parameters. Uniqueness comes from the launchId parameter instead.
        return new JobBuilder(JOB_NAME, jobRepository)
                .start(processMessagesStep)
                .build();
    }

    @Bean
    public Step processMessagesStep(JobRepository jobRepository,
                                    AppProperties properties,
                                    PendingMessagesReader pendingMessagesReader,
                                    DetectorPipelineProcessor detectorPipelineProcessor,
                                    MailMessageWriter mailMessageWriter,
                                    ProcessingFailureListener processingFailureListener,
                                    ProcessingMetrics processingMetrics) {
        return new StepBuilder(STEP_NAME, jobRepository)
                .<MailMessage, ProcessedMessage>chunk(properties.processing().chunkSize())
                .reader(pendingMessagesReader)
                .processor(detectorPipelineProcessor)
                .writer(mailMessageWriter)
                .listener(processingMetrics)
                .faultTolerant()
                .skip(MailProcessingException.class)
                .skipLimit(properties.processing().skipLimit())
                .skipListener(processingFailureListener)
                .build();
    }

    @Bean
    public ProcessingMetrics processingMetrics(MeterRegistry meterRegistry) {
        return new ProcessingMetrics(meterRegistry);
    }

    /**
     * Scoped to the step because the optional job parameters are only known at launch time.
     */
    @Bean
    @StepScope
    public PendingMessagesReader pendingMessagesReader(
            MessageRepository messages,
            AppProperties properties,
            @Value("#{jobParameters['" + PARAM_ACCOUNT_ID + "']}") Long accountId,
            @Value("#{jobParameters['" + PARAM_SINCE_MESSAGE_ID + "']}") Long sinceMessageId) {
        long since = sinceMessageId == null ? 0L : sinceMessageId;
        return new PendingMessagesReader(messages, accountId, since, properties.processing().chunkSize());
    }

    @Bean
    @StepScope
    public DetectorPipelineProcessor detectorPipelineProcessor(
            DetectorRegistry registry,
            EmlStore emlStore,
            MailContextFactory contextFactory,
            FolderCache folderCache,
            ReportExtractor reportExtractor,
            UiText text,
            @Value("#{stepExecution.jobExecutionId}") long jobExecutionId) {
        return new DetectorPipelineProcessor(registry, emlStore, contextFactory, folderCache, reportExtractor,
                text, jobExecutionId);
    }

    @Bean
    public MailMessageWriter mailMessageWriter(MessageRepository messages,
                                               MessageFolderRepository messageFolders,
                                               MessageReportRepository messageReports,
                                               ProcessingEventRepository events) {
        return new MailMessageWriter(messages, messageFolders, messageReports, events);
    }

    @Bean
    public ProcessingFailureListener processingFailureListener(MessageRepository messages, UiText text) {
        return new ProcessingFailureListener(messages, text);
    }
}
