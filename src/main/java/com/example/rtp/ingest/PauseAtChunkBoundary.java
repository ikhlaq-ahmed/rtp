package com.example.rtp.ingest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.launch.JobExecutionNotRunningException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.listener.ChunkListener;
import org.springframework.batch.core.scope.context.StepContext;
import org.springframework.batch.core.scope.context.StepSynchronizationManager;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.stereotype.Component;

/**
 * Makes a pause take effect only between chunks. After each committed chunk it checks whether the file has been
 * paused (IngestControl) and, if so, stops the job right there.
 *
 * <p>Asking Spring Batch to stop from another thread lands wherever the step happens to be: in Spring Batch 6 a
 * stop arriving in the middle of a chunk fails it ("Unable to process chunk") and the run ends FAILED instead of
 * STOPPED. Found with the workbench's pause-resume drill. The restart was still correct, but a pause must not
 * look like a failure. One small query per chunk of 500 RTPs.
 */
@Component
class PauseAtChunkBoundary implements ChunkListener<RtpCandidate, NewRtp> {

    private static final Logger log = LoggerFactory.getLogger(PauseAtChunkBoundary.class);

    private final InboundFileStore files;
    private final JobOperator jobOperator;

    PauseAtChunkBoundary(InboundFileStore files, JobOperator jobOperator) {
        this.files = files;
        this.jobOperator = jobOperator;
    }

    @Override
    public void afterChunk(Chunk<NewRtp> chunk) {
        StepContext context = StepSynchronizationManager.getContext();
        if (context == null) {
            return;
        }
        Long fileId = context.getStepExecution().getJobExecution().getJobParameters().getLong(IngestJobConfig.PARAM_FILE_ID);
        if (fileId == null || !files.isPaused(fileId)) {
            return;
        }
        JobExecution execution = context.getStepExecution().getJobExecution();
        try {
            jobOperator.stop(execution);
            log.info("Ingest of file {} paused: execution {} stops after this chunk", fileId, execution.getId());
        } catch (JobExecutionNotRunningException alreadyStopping) {
            // a second check in the same stop: nothing more to do
        }
    }
}
