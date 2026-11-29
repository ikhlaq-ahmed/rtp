package com.example.rtp.itreal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.rtp.ingest.IngestOutcome;
import com.example.rtp.ingest.IngestService;
import com.example.rtp.outbox.OutboxPublisher;
import com.example.rtp.payment.PaymentService;
import com.example.rtp.reporting.DeltaReporter;
import com.example.rtp.testsupport.Pain002Xml;
import com.example.rtp.testsupport.Pain013Xml;
import jakarta.jms.TextMessage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * The whole flow against real MSSQL and IBM MQ: proves the Flyway migrations run on SQL Server and that
 * pain.001 / pain.002 travel over MQ with their properties (ADR-0005). Run with ./mvnw verify -Pit-real.
 * The Payment App is simulated: this test answers each pain.001 with a group-level ACSC pain.002.
 */
@Tag("it-real")
@SpringBootTest
@ActiveProfiles("it-real")
@Import(IbmMqTestConfig.class)
class RealInfrastructureIT {

    @TempDir Path dir;

    @Autowired IngestService ingest;
    @Autowired PaymentService payments;
    @Autowired OutboxPublisher publisher;
    @Autowired DeltaReporter reporter;
    @Autowired JmsTemplate jms;
    @Autowired JdbcClient jdbc;
    @Value("${rtp.payment.queue}") String pain001Queue;
    @Value("${rtp.outcome.queue}") String pain002Queue;
    @Value("${rtp.it.rtps}") int rtps;

    @Test
    void endToEndOnMssqlAndIbmMq() throws Exception {
        String msgId = "IT-" + UUID.randomUUID().toString().substring(0, 8);
        Path file = dir.resolve(msgId + ".xml");
        // Execution date and expiry far enough ahead for any day the suite runs.
        Files.writeString(file, Pain013Xml.document(msgId).withTransactions(rtps).xml()
                .replace("2026-11-30", java.time.LocalDate.now().plusDays(3).toString())
                .replace("2026-12-01T00:00:00", java.time.LocalDate.now().plusDays(10) + "T00:00:00"));

        IngestOutcome outcome = ingest.ingest(file);
        payments.buildPayments();
        List<String> pain001s = jdbc.sql("""
                        SELECT DISTINCT r.pain001_msg_id FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE d.inbound_file_id = :f AND r.pain001_msg_id IS NOT NULL""")
                .param("f", outcome.fileId()).query(String.class).list();
        assertThat(pain001s).isNotEmpty();
        while (publisher.publishDue() > 0) {
            // drain
        }

        jms.setReceiveTimeout(30_000);
        String selector = "rtpMessageId IN ('" + String.join("','", pain001s) + "')";
        for (int i = 0; i < pain001s.size(); i++) {
            TextMessage pain001 = (TextMessage) jms.receiveSelected(pain001Queue, selector);
            assertThat(pain001).isNotNull();
            String id = pain001.getStringProperty("rtpMessageId");
            jms.convertAndSend(pain002Queue, Pain002Xml.report("ITS-" + id.substring(0, 20), id).groupStatus("ACSC").xml());
        }

        await().atMost(Duration.ofMinutes(5)).until(() -> jdbc.sql("""
                        SELECT COUNT(*) FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE d.inbound_file_id = :f AND r.current_status = 'SETTLED'""")
                .param("f", outcome.fileId()).query(Integer.class).single() == rtps);
        assertThat(reporter.report()).isPositive();
    }
}
