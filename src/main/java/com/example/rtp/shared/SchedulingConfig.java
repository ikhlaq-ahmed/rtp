package com.example.rtp.shared;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** All @Scheduled jobs (FileAct poller, sweepers, reporter, outbox). Off in tests, which call the services directly. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "rtp.scheduling.enabled", matchIfMissing = true)
@EnableScheduling
class SchedulingConfig {

    /**
     * Several threads, so a long reporter run doesn't hold up the outbox; each run starts its own trace
     * (plan rule 11), which the messages it writes carry onwards.
     */
    @Bean
    ThreadPoolTaskScheduler taskScheduler(@Value("${rtp.scheduling.pool-size:4}") int poolSize) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(poolSize);
        scheduler.setThreadNamePrefix("rtp-scheduled-");
        scheduler.setTaskDecorator(task -> () -> {
            try (var ignored = Trace.continueOrStart(null)) {
                task.run();
            }
        });
        return scheduler;
    }
}
