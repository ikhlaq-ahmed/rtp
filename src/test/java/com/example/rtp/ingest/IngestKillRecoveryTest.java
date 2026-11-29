package com.example.rtp.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;

import com.example.rtp.testsupport.Pain013Xml;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * A hard kill (kill -9, power loss) mid-file. Unlike a thrown exception, it leaves the batch execution marked
 * STARTED, and Spring Batch then refuses to restart it. Found live with the workbench: the file was retried every
 * poll and never resumed. The ingest must recover the dead execution and resume from the last committed chunk.
 */
@SpringBootTest(properties = {"rtp.ingest.chunk-size=2", "rtp.decision.auto=false"})
class IngestKillRecoveryTest {

    @TempDir Path dir;

    @MockitoSpyBean RtpWriter rtpWriter;
    @Autowired IngestService ingest;
    @Autowired JdbcClient jdbc;

    @Test
    void aFileWhoseProcessWasKilledMidChunkResumesWhereItStopped() throws Exception {
        Path file = dir.resolve("killed.xml");
        Files.writeString(file, Pain013Xml.document("KILL-" + UUID.randomUUID().toString().substring(0, 8)).withTransactions(7).xml());
        AtomicInteger chunks = new AtomicInteger();
        doAnswer(inv -> {
            Object r = inv.callRealMethod();
            if (chunks.incrementAndGet() == 2) {
                throw new TransientDataAccessResourceException("the process dies here");
            }
            return r;
        }).when(rtpWriter).write(any());

        IngestOutcome first = ingest.ingest(file);
        assertThat(first.status()).isEqualTo(InboundFileStatus.RECEIVED);
        // What a kill leaves behind, unlike the exception above: the execution and its step still "running".
        long execution = jdbc.sql("""
                        SELECT MAX(e.JOB_EXECUTION_ID) FROM BATCH_JOB_EXECUTION e
                        JOIN BATCH_JOB_EXECUTION_PARAMS p ON p.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID
                        WHERE p.PARAMETER_NAME = 'fileId' AND p.PARAMETER_VALUE = :f""")
                .param("f", String.valueOf(first.fileId())).query(Long.class).single();
        jdbc.sql("UPDATE BATCH_JOB_EXECUTION SET STATUS = 'STARTED', EXIT_CODE = 'UNKNOWN', END_TIME = NULL WHERE JOB_EXECUTION_ID = :e")
                .param("e", execution).update();
        jdbc.sql("UPDATE BATCH_STEP_EXECUTION SET STATUS = 'STARTED', EXIT_CODE = 'EXECUTING', END_TIME = NULL WHERE JOB_EXECUTION_ID = :e")
                .param("e", execution).update();
        doCallRealMethod().when(rtpWriter).write(any());

        IngestOutcome resumed = ingest.ingest(file);

        assertThat(resumed).isEqualTo(new IngestOutcome(first.fileId(), InboundFileStatus.ACCEPTED));
        assertThat(jdbc.sql("""
                        SELECT COUNT(*), COUNT(DISTINCT r.doc_seq) FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE d.inbound_file_id = :f""")
                .param("f", first.fileId()).query((rs, i) -> rs.getInt(1) + "/" + rs.getInt(2)).single())
                .as("all 7 RTPs, none twice").isEqualTo("7/7");
    }
}
