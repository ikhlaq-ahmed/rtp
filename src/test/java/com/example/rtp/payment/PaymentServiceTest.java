package com.example.rtp.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.ingest.IngestOutcome;
import com.example.rtp.ingest.IngestService;
import com.example.rtp.outbox.OutboxPublisher;
import com.example.rtp.testsupport.Pain013Xml;
import jakarta.jms.TextMessage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.test.context.bean.override.convention.TestBean;

/** The whole chain to the Payment App: ingest, Decision, pain.001 + outbox in one transaction, publish to MQ. */
@SpringBootTest(properties = "rtp.payment.max-txs-per-file=2")
class PaymentServiceTest {

    static final Instant NOW = Instant.parse("2026-11-28T09:00:00Z");

    @TestBean
    Clock clock;

    static Clock clock() {
        return Clock.fixed(NOW, ZoneId.of("Europe/Brussels"));
    }

    @TempDir Path dir;

    @Autowired IngestService ingest;
    @Autowired PaymentService payments;
    @Autowired OutboxPublisher publisher;
    @Autowired JdbcClient jdbc;
    @Autowired JmsTemplate jms;

    @Test
    void acceptedRtpsBecomePain001FilesInTheOutboxAndThenOnTheQueue() throws Exception {
        String msgId = "PAY-" + UUID.randomUUID().toString().substring(0, 8);
        IngestOutcome outcome = ingest(Pain013Xml.document(msgId).withTransactions(3).xml());

        List<Map<String, Object>> rtps = rows("""
                SELECT r.instr_id, r.current_status, r.pain001_msg_id, r.pmt_inf_id FROM rtp r
                JOIN inbound_document d ON d.id = r.inbound_document_id WHERE d.inbound_file_id = :f ORDER BY r.doc_seq""",
                outcome.fileId());
        assertThat(rtps).extracting(r -> r.get("current_status")).containsOnly("IN_PAIN001");
        assertThat(rtps).allSatisfy(r -> assertThat(r.get("pain001_msg_id")).isNotNull());
        List<Object> fileMsgIds = rtps.stream().map(r -> r.get("pain001_msg_id")).distinct().toList();
        assertThat(fileMsgIds).as("3 payments, max 2 per file").hasSize(2);

        for (Object pain001MsgId : fileMsgIds) {
            Map<String, Object> outbox = lower(jdbc.sql("""
                            SELECT destination, message_type, payload, published_at FROM outbox
                            WHERE message_type = 'PAIN001' AND message_key = :k""")
                    .param("k", pain001MsgId).query().singleRow());
            assertThat(outbox.get("destination")).isEqualTo("RTP.PAIN001.OUT");
            assertThat(outbox.get("published_at")).isNull();
            assertThat((String) outbox.get("payload")).contains("<MsgId>" + pain001MsgId + "</MsgId>");
        }
        String instrId = (String) rtps.getFirst().get("instr_id");
        assertThat(jdbc.sql("SELECT source_msg_id FROM status_history WHERE instr_id = :id AND to_status = 'IN_PAIN001'")
                .param("id", instrId).query(String.class).single()).isEqualTo(rtps.getFirst().get("pain001_msg_id"));

        publisher.publishDue();

        jms.setReceiveTimeout(5_000);
        List<String> received = new java.util.ArrayList<>();
        for (int i = 0; i < fileMsgIds.size(); i++) {
            TextMessage m = (TextMessage) jms.receiveSelected("RTP.PAIN001.OUT", "rtpMessageType = 'PAIN001' AND rtpMessageId IN ("
                    + String.join(",", fileMsgIds.stream().map(id -> "'" + id + "'").toList()) + ")");
            assertThat(m).as("message %d on the queue", i).isNotNull();
            received.add(m.getStringProperty("rtpMessageId"));
            assertThat(m.getText()).contains("urn:iso:std:iso:20022:tech:xsd:pain.001.001.03")
                    .contains("<MsgId>" + m.getStringProperty("rtpMessageId") + "</MsgId>");
        }
        assertThat(received).containsExactlyInAnyOrderElementsOf(fileMsgIds.stream().map(Object::toString).toList());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM outbox WHERE message_type = 'PAIN001' AND published_at IS NULL AND message_key IN (:k)")
                .param("k", fileMsgIds).query(Integer.class).single()).isZero();
    }

    @Test
    void serviceLevelLocalInstrumentAndRemittanceTravelFromPain013ToPain001() throws IOException {
        String msgId = "PAY-" + UUID.randomUUID().toString().substring(0, 8);
        IngestOutcome outcome = ingest(Pain013Xml.document(msgId)
                .pmtInf("INST-BLOCK").paymentType("SEPA", "INST")
                .tx(Pain013Xml.Tx.of(msgId + "-1", "5.00").withCreditorReference("RF18539007547034"))
                .done()
                .pmtInf("PLAIN-BLOCK")
                .tx(Pain013Xml.Tx.of(msgId + "-2", "6.00").withRemittanceText("Invoice 2026-0042"))
                .done()
                .xml());

        String pain001MsgId = jdbc.sql("""
                        SELECT DISTINCT r.pain001_msg_id FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE d.inbound_file_id = :f""").param("f", outcome.fileId()).query(String.class).single();
        String xml = jdbc.sql("SELECT payload FROM outbox WHERE message_type = 'PAIN001' AND message_key = :k")
                .param("k", pain001MsgId).query(String.class).single();

        assertThat(xml).contains("<LclInstrm><Cd>INST</Cd></LclInstrm>")
                .contains("<Ref>RF18539007547034</Ref>")
                .contains("<Ustrd>Invoice 2026-0042</Ustrd>");
        assertThat(xml.split("<PmtInf>", -1)).as("INST and plain SCT never share a PmtInf").hasSize(3);
    }

    @Test
    void buildingAgainCreatesNothingNew() throws IOException {
        ingest(Pain013Xml.document("PAY-" + UUID.randomUUID().toString().substring(0, 8)).withTransactions(2).xml());

        assertThat(payments.buildPayments()).isZero();
    }

    private IngestOutcome ingest(String xml) throws IOException {
        Path file = dir.resolve("in-" + System.nanoTime() + ".xml");
        Files.writeString(file, xml);
        return ingest.ingest(file);
    }

    private List<Map<String, Object>> rows(String sql, long fileId) {
        return jdbc.sql(sql).param("f", fileId).query().listOfRows().stream().map(PaymentServiceTest::lower).toList();
    }

    private static Map<String, Object> lower(Map<String, Object> row) {
        Map<String, Object> out = new java.util.HashMap<>();
        row.forEach((k, v) -> out.put(k.toLowerCase(), v));
        return out;
    }
}
