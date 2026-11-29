package com.example.rtp.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.example.rtp.outbox.OutboxPublisher;
import com.example.rtp.payment.PaymentService;
import com.example.rtp.reporting.DeltaReporter;
import com.example.rtp.testsupport.Pain002Xml;
import com.example.rtp.testsupport.Pain013Xml;
import jakarta.jms.TextMessage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * Phase 8: a generated 10,000-RTP file end to end, with a crash injected in the middle of a chunk.
 * Ingest -> crash -> redelivery resumes -> Decisions -> 10 pain.001 over MQ -> a simulated Payment App answers
 * with pain.002 -> every Payment settled -> the file reconciles -> pain.014 for the Decisions and the outcomes.
 */
@SpringBootTest
class TenThousandRtpEndToEndIT {

    private static final Logger log = LoggerFactory.getLogger(TenThousandRtpEndToEndIT.class);
    static final int RTPS = 10_000;
    static final int CRASH_ON_CHUNK = 7; // chunk size 500: chunks 1-6 commit, the 7th crashes half-written

    @TestBean
    Clock clock;

    static Clock clock() {
        return Clock.fixed(Instant.parse("2026-11-28T09:00:00Z"), ZoneId.of("Europe/Brussels"));
    }

    @TempDir Path dir;

    @MockitoSpyBean RtpWriter rtpWriter;
    @Autowired IngestService ingest;
    @Autowired PaymentService payments;
    @Autowired OutboxPublisher publisher;
    @Autowired DeltaReporter reporter;
    @Autowired JmsTemplate jms;
    @Autowired JdbcClient jdbc;

    @Test
    void tenThousandRtpsSurviveAMidChunkCrashAndSettleReconcileAndReport() throws Exception {
        String msgId = "LOAD-" + UUID.randomUUID().toString().substring(0, 8);
        Path file = dir.resolve(msgId + ".xml");
        Files.writeString(file, Pain013Xml.document(msgId).withTransactions(RTPS).xml());
        AtomicInteger chunks = new AtomicInteger();
        doAnswer(inv -> {
            Object result = inv.callRealMethod();
            if (chunks.incrementAndGet() == CRASH_ON_CHUNK) {
                throw new TransientDataAccessResourceException("injected crash after writing chunk " + CRASH_ON_CHUNK);
            }
            return result;
        }).when(rtpWriter).write(any());
        long t0 = System.nanoTime();

        // 1. The crash: the half-written chunk rolls back, the six before it stay.
        IngestOutcome crashed = ingest.ingest(file);
        assertThat(crashed.status()).isEqualTo(InboundFileStatus.RECEIVED);
        assertThat(rtpCount(crashed.fileId())).isEqualTo((CRASH_ON_CHUNK - 1) * 500);

        // 2. FileAct redelivers the same file: the ingest resumes where it stopped.
        IngestOutcome resumed = ingest.ingest(file);
        assertThat(resumed).isEqualTo(new IngestOutcome(crashed.fileId(), InboundFileStatus.ACCEPTED));
        long fileId = resumed.fileId();
        assertThat(rtpCount(fileId)).isEqualTo(RTPS);
        assertThat(scalar("""
                SELECT COUNT(DISTINCT r.doc_seq) FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                WHERE d.inbound_file_id = :f""", fileId)).as("no RTP twice").isEqualTo(RTPS);
        assertThat(scalar("""
                SELECT COUNT(*) FROM status_history h JOIN rtp r ON r.instr_id = h.instr_id
                JOIN inbound_document d ON d.id = r.inbound_document_id
                WHERE d.inbound_file_id = :f AND h.from_status IS NULL""", fileId)).as("one creation each").isEqualTo(RTPS);
        long ingested = System.nanoTime();

        // 3. Decisions and pain.001 ran on the file-loaded event.
        payments.buildPayments();
        List<String> pain001s = jdbc.sql("""
                        SELECT DISTINCT r.pain001_msg_id FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE d.inbound_file_id = :f""").param("f", fileId).query(String.class).list();
        assertThat(pain001s).doesNotContainNull().hasSize(RTPS / 1000);
        assertThat(statusCounts(fileId)).containsExactly(Map.entry("IN_PAIN001", RTPS));
        long built = System.nanoTime();

        // 4. First Status Report: 10,000 ACCP.
        assertThat(reporter.report()).isPositive();
        assertThat(reportItems(msgId, "ACCP")).isEqualTo(RTPS);

        // 5. Publish, and let a simulated Payment App settle every pain.001 with one group-level ACSC.
        while (publisher.publishDue() > 0) {
            // drain
        }
        jms.setReceiveTimeout(10_000);
        String selector = "rtpMessageId IN ('" + String.join("','", pain001s) + "')";
        for (int i = 0; i < pain001s.size(); i++) {
            TextMessage pain001 = (TextMessage) jms.receiveSelected("RTP.PAIN001.OUT", selector);
            assertThat(pain001).as("pain.001 %d on MQ", i).isNotNull();
            assertThat(pain001.getStringProperty("traceparent")).as("trace propagated").isNotNull();
            String id = pain001.getStringProperty("rtpMessageId");
            String traceparent = pain001.getStringProperty("traceparent");
            jms.convertAndSend("RTP.PAIN002.IN", Pain002Xml.report("STS-" + id.substring(0, 20), id)
                    .groupStatus("ACSC").xml(), m -> {
                m.setStringProperty("traceparent", traceparent);
                return m;
            });
        }
        await().atMost(Duration.ofMinutes(3)).pollInterval(Duration.ofSeconds(1))
                .until(() -> statusCounts(fileId).equals(Map.of("SETTLED", RTPS)));
        long settled = System.nanoTime();

        // 6. The file reconciles (triggered by each pain.002) and the outcomes are reported.
        await().atMost(Duration.ofSeconds(30)).until(() -> jdbc.sql("""
                        SELECT COUNT(*) FROM file_reconciliation WHERE inbound_file_id = :f AND complete = 1
                          AND settled_count = :n AND count_check = 'BALANCED' AND amount_check = 'BALANCED'""")
                .param("f", fileId).param("n", RTPS).query(Integer.class).single() == 1);
        reporter.report();
        assertThat(reportItems(msgId, "ACSC")).isEqualTo(RTPS);
        long done = System.nanoTime();

        log.info("10k end to end: ingest with crash + resume {} s, decisions + pain.001 {} s, pain.002 {} s, "
                        + "reconcile + report {} s, total {} s",
                secs(t0, ingested), secs(ingested, built), secs(built, settled), secs(settled, done), secs(t0, done));
        assertThat(Duration.ofNanos(done - t0)).as("a generous ceiling to catch pathological slowdowns")
                .isLessThan(Duration.ofMinutes(5));
    }

    private int rtpCount(long fileId) {
        return scalar("""
                SELECT COUNT(*) FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                WHERE d.inbound_file_id = :f""", fileId);
    }

    private int scalar(String sql, long fileId) {
        return jdbc.sql(sql).param("f", fileId).query(Integer.class).single();
    }

    private Map<String, Integer> statusCounts(long fileId) {
        Map<String, Integer> counts = new java.util.TreeMap<>();
        jdbc.sql("""
                        SELECT r.current_status, COUNT(*) FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE d.inbound_file_id = :f GROUP BY r.current_status""")
                .param("f", fileId).query((rs, i) -> counts.put(rs.getString(1), rs.getInt(2))).list();
        return counts;
    }

    private int reportItems(String documentMsgId, String code) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM status_report_item i JOIN outbound_pain014 p ON p.msg_id = i.pain014_msg_id
                        JOIN inbound_document d ON d.id = p.inbound_document_id
                        WHERE d.msg_id = :m AND i.reported_code = :c""")
                .param("m", documentMsgId).param("c", code).query(Integer.class).single();
    }

    private static String secs(long from, long to) {
        return String.format("%.1f", (to - from) / 1e9);
    }
}
