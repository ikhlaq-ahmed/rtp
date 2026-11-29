package com.example.rtp.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.rtp.testsupport.Pain013Xml;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.batch.core.listener.ChunkListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Pausing a file mid-load and resuming it. Spring Batch stops at a chunk boundary, the poller leaves a paused file
 * alone, and the restart continues from the last committed chunk: every RTP exactly once.
 */
@SpringBootTest(properties = {"rtp.ingest.chunk-size=2", "rtp.decision.auto=false", "rtp.ops.enabled=true"})
@AutoConfigureMockMvc
@Import(IngestPauseResumeTest.PauseAfterSecondChunk.class)
class IngestPauseResumeTest {

    /** Someone presses Pause right after the second chunk of an armed run commits. */
    @TestConfiguration
    static class PauseAfterSecondChunk {
        static final AtomicBoolean ARMED = new AtomicBoolean();
        static final AtomicInteger CHUNKS = new AtomicInteger();

        @Bean
        ChunkListener<RtpCandidate, NewRtp> pressPause(IngestControl control) {
            return new ChunkListener<>() {
                @Override
                public void afterChunk(org.springframework.batch.infrastructure.item.Chunk<NewRtp> chunk) {
                    if (ARMED.get() && CHUNKS.incrementAndGet() == 2) {
                        long fileId = org.springframework.batch.core.scope.context.StepSynchronizationManager.getContext()
                                .getStepExecution().getJobExecution().getJobParameters().getLong(IngestJobConfig.PARAM_FILE_ID);
                        control.pause(fileId);
                    }
                }
            };
        }
    }

    @TempDir Path dir;

    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean RtpWriter rtpWriter;
    @Autowired IngestService ingest;
    @Autowired IngestControl control;
    @Autowired JdbcClient jdbc;
    @Autowired MockMvc mvc;

    @Test
    void aPausedFileStopsAtAChunkBoundaryStaysPausedAndResumesWhereItStopped() throws Exception {
        Path file = dir.resolve("paused.xml");
        Files.writeString(file, Pain013Xml.document("PAUSE-" + UUID.randomUUID().toString().substring(0, 8)).withTransactions(9).xml());
        PauseAfterSecondChunk.CHUNKS.set(0);
        PauseAfterSecondChunk.ARMED.set(true);

        IngestOutcome first = ingest.ingest(file);
        PauseAfterSecondChunk.ARMED.set(false);

        long fileId = first.fileId();
        assertThat(first.status()).isEqualTo(InboundFileStatus.RECEIVED);
        IngestControl.State paused = control.state(fileId);
        assertThat(paused.paused()).isTrue();
        assertThat(paused.jobStatus()).isEqualTo("STOPPED");
        int loaded = rtps(fileId);
        assertThat(loaded).as("stopped at a chunk boundary, before the end").isBetween(4, 8).isEven();
        assertThat(paused.writeCount()).isEqualTo(loaded);

        // The poller comes back while the file is paused: nothing moves, no new run.
        assertThat(ingest.ingest(file).status()).isEqualTo(InboundFileStatus.RECEIVED);
        assertThat(rtps(fileId)).isEqualTo(loaded);
        assertThat(executions(fileId)).isEqualTo(1);
        mvc.perform(get("/api/ops/ingest/{id}", fileId)).andExpect(jsonPath("$.paused").value(true))
                .andExpect(jsonPath("$.jobStatus").value("STOPPED"));

        mvc.perform(post("/api/ops/ingest/{id}/resume", fileId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.paused").value(false));
        IngestOutcome resumed = ingest.ingest(file);   // the next poll

        assertThat(resumed).isEqualTo(new IngestOutcome(fileId, InboundFileStatus.ACCEPTED));
        assertThat(jdbc.sql("""
                        SELECT COUNT(*), COUNT(DISTINCT r.doc_seq) FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE d.inbound_file_id = :f""")
                .param("f", fileId).query((rs, i) -> rs.getInt(1) + "/" + rs.getInt(2)).single())
                .as("all 9 RTPs, none twice").isEqualTo("9/9");
        assertThat(executions(fileId)).as("the stopped run, then the restart").isEqualTo(2);
        assertThat(control.state(fileId).jobStatus()).isEqualTo("COMPLETED");

        // A loaded file can't be paused any more; an unknown one doesn't exist.
        assertThatThrownBy(() -> control.pause(fileId)).isInstanceOf(IngestControl.NotPausable.class);
        mvc.perform(post("/api/ops/ingest/{id}/pause", fileId)).andExpect(status().isConflict());
        mvc.perform(post("/api/ops/ingest/{id}/pause", 987_654_321L)).andExpect(status().isNotFound());
    }

    /**
     * Found by the workbench drill: a Pause pressed while a chunk is being written. Spring Batch 6 fails a step that
     * is stopped mid-chunk, so the stop is only ever applied after a commit (PauseAtChunkBoundary): STOPPED, not FAILED.
     */
    @Test
    void aPausePressedMidChunkStillStopsCleanlyAtTheBoundary() throws Exception {
        Path file = dir.resolve("mid-chunk.xml");
        Files.writeString(file, Pain013Xml.document("MID-" + UUID.randomUUID().toString().substring(0, 8)).withTransactions(9).xml());
        AtomicInteger writes = new AtomicInteger();
        org.mockito.Mockito.doAnswer(inv -> {
            if (writes.incrementAndGet() == 2) {
                // someone else presses Pause now, in the middle of chunk 2 (another thread, its own commit)
                long fileId = org.springframework.batch.core.scope.context.StepSynchronizationManager.getContext()
                        .getStepExecution().getJobExecution().getJobParameters().getLong(IngestJobConfig.PARAM_FILE_ID);
                Thread press = new Thread(() -> control.pause(fileId));
                press.start();
                press.join();
            }
            return inv.callRealMethod();
        }).when(rtpWriter).write(org.mockito.ArgumentMatchers.any());

        IngestOutcome first = ingest.ingest(file);
        org.mockito.Mockito.doCallRealMethod().when(rtpWriter).write(org.mockito.ArgumentMatchers.any());

        IngestControl.State state = control.state(first.fileId());
        assertThat(state.jobStatus()).isEqualTo("STOPPED");
        assertThat(rtps(first.fileId())).as("chunk 2 finished and committed, then the job stopped").isEqualTo(4);
        control.resume(first.fileId());
        assertThat(ingest.ingest(file).status()).isEqualTo(InboundFileStatus.ACCEPTED);
        assertThat(rtps(first.fileId())).isEqualTo(9);
    }

    private int rtps(long fileId) {
        return jdbc.sql("SELECT COUNT(*) FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id WHERE d.inbound_file_id = :f")
                .param("f", fileId).query(Integer.class).single();
    }

    private int executions(long fileId) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM BATCH_JOB_EXECUTION_PARAMS
                        WHERE PARAMETER_NAME = 'fileId' AND PARAMETER_VALUE = :f""")
                .param("f", String.valueOf(fileId)).query(Integer.class).single();
    }
}
