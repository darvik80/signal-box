package dev.cogitor.signal.config;

import dev.cogitor.signal.mail.MailChannels;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.integration.channel.ExecutorChannel;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * Spring Integration wiring. Ingest is executed on a dedicated single thread: SQLite allows only one
 * writer at a time, so serializing the ingest path keeps {@code SQLITE_BUSY} out of the picture.
 */
@Configuration
public class IntegrationConfig {

    @Bean(MailChannels.INGEST)
    public ExecutorChannel mailIngestChannel(ThreadPoolTaskExecutor mailIngestExecutor) {
        return new ExecutorChannel(mailIngestExecutor);
    }

    @Bean
    public ThreadPoolTaskExecutor mailIngestExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(2000);
        executor.setThreadNamePrefix("mail-ingest-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        return executor;
    }
}
