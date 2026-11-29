package com.example.rtp.ingest;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.stereotype.Service;

/**
 * Pauses and resumes the loading of one Inbound File, for operations and for testing restartability.
 * <ul>
 *   <li><b>Pause</b> marks the file (inbound_file.paused_at). Its running job stops at the end of the chunk in
 *       progress ({@link PauseAtChunkBoundary}): everything committed stays, nothing is half written. While paused, the
 *       poller leaves the file in archive/PROCESSING, even across restarts.</li>
 *   <li><b>Resume</b> clears the mark. The poller picks the file up on its next poll and Spring Batch restarts the
 *       stopped execution from its last committed chunk, so no RTP is loaded twice or missed.</li>
 * </ul>
 * Only a file still loading (RECEIVED) can be paused. Decisions and later steps start only once a file is
 * completely loaded, so they never see a paused file's RTPs.
 */
@Service
public class IngestControl {

    private static final Logger log = LoggerFactory.getLogger(IngestControl.class);

    public record State(long fileId, String fileStatus, boolean paused, String jobStatus, Long executionId,
                        long readCount, long writeCount, long commitCount) {
    }

    /** A request that cannot apply to this file as it is (unknown, or no longer loading). */
    public static class NotPausable extends RuntimeException {
        private final boolean unknown;

        NotPausable(String message, boolean unknown) {
            super(message);
            this.unknown = unknown;
        }

        public boolean unknown() {
            return unknown;
        }
    }

    private final InboundFileStore files;
    private final JobRepository jobRepository;
    private final Clock clock;

    IngestControl(InboundFileStore files, JobRepository jobRepository, Clock clock) {
        this.files = files;
        this.jobRepository = jobRepository;
        this.clock = clock;
    }

    public State pause(long fileId) {
        InboundFileStatus status = files.status(fileId).orElseThrow(() -> new NotPausable("No inbound file " + fileId, true));
        if (status != InboundFileStatus.RECEIVED) {
            throw new NotPausable("File " + fileId + " is " + status + ": only a file still loading can be paused", false);
        }
        files.setPaused(fileId, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        log.info("Ingest of file {} paused; a running load stops at the end of its current chunk", fileId);
        return state(fileId);
    }

    public State resume(long fileId) {
        InboundFileStatus status = files.status(fileId).orElseThrow(() -> new NotPausable("No inbound file " + fileId, true));
        files.setPaused(fileId, null);
        log.info("Ingest of file {} resumed ({}); the poller restarts it from its last committed chunk", fileId, status);
        return state(fileId);
    }

    public State state(long fileId) {
        InboundFileStatus status = files.status(fileId).orElseThrow(() -> new NotPausable("No inbound file " + fileId, true));
        Optional<JobExecution> last = lastExecution(fileId);
        long read = 0;
        long written = 0;
        long commits = 0;
        if (last.isPresent()) {
            for (StepExecution s : last.get().getStepExecutions()) {
                read += s.getReadCount();
                written += s.getWriteCount();
                commits += s.getCommitCount();
            }
        }
        return new State(fileId, status.name(), files.isPaused(fileId),
                last.map(e -> e.getStatus().name()).orElse(null), last.map(JobExecution::getId).orElse(null),
                read, written, commits);
    }

    boolean isPaused(long fileId) {
        return files.isPaused(fileId);
    }

    /** The newest execution of this file's job instance; identified by the fileId parameter alone. */
    private Optional<JobExecution> lastExecution(long fileId) {
        JobParameters params = new JobParametersBuilder().addLong(IngestJobConfig.PARAM_FILE_ID, fileId).toJobParameters();
        return Optional.ofNullable(jobRepository.getLastJobExecution(IngestJobConfig.JOB_NAME, params));
    }
}
