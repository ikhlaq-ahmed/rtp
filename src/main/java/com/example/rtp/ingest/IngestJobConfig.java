package com.example.rtp.ingest;

import com.example.rtp.lifecycle.StatusChanger;
import java.nio.file.Path;
import java.time.Clock;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** The pain.013 load job: one chunk-oriented step, StAX reader, ~500 RTPs per committed chunk. */
@Configuration(proxyBeanMethods = false)
class IngestJobConfig {

    static final String JOB_NAME = "pain013IngestJob";
    static final String PARAM_FILE_ID = "fileId";
    static final String PARAM_PATH = "path";

    @Bean
    Pain013Precheck pain013Precheck() {
        return new Pain013Precheck(Pain013Schema.load());
    }

    @Bean
    Job pain013IngestJob(JobRepository jobRepository, Step loadRtpsStep) {
        return new JobBuilder(JOB_NAME, jobRepository).start(loadRtpsStep).build();
    }

    @Bean
    Step loadRtpsStep(JobRepository jobRepository, PlatformTransactionManager transactionManager,
                      Pain013Reader pain013Reader, RtpCandidateProcessor rtpCandidateProcessor, RtpWriter rtpWriter,
                      @Value("${rtp.ingest.chunk-size:500}") int chunkSize,
                      org.springframework.beans.factory.ObjectProvider<org.springframework.batch.core.listener.ChunkListener<RtpCandidate, NewRtp>> chunkListeners) {
        var step = new StepBuilder("loadRtpsStep", jobRepository)
                .<RtpCandidate, NewRtp>chunk(chunkSize)
                .transactionManager(transactionManager)
                .reader(pain013Reader)
                .processor(rtpCandidateProcessor)
                .writer(rtpWriter);
        chunkListeners.orderedStream().forEach(step::listener);   // PauseAtChunkBoundary (and test listeners)
        return step.build();
    }

    @Bean
    @StepScope
    Pain013Reader pain013Reader(@Value("#{jobParameters['" + PARAM_PATH + "']}") String path) {
        return new Pain013Reader(Path.of(path));
    }

    @Bean
    @StepScope
    RtpCandidateProcessor rtpCandidateProcessor(IngestRuns runs,
                                                @Value("#{jobParameters['" + PARAM_FILE_ID + "']}") Long fileId) {
        return new RtpCandidateProcessor(runs.get(fileId));
    }

    @Bean
    RtpWriter rtpWriter(NamedParameterJdbcTemplate jdbc, StatusChanger statusChanger, Clock clock) {
        return new RtpWriter(jdbc, statusChanger, clock);
    }
}
