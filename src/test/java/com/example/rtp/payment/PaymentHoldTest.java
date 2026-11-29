package com.example.rtp.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.ingest.IngestService;
import com.example.rtp.testsupport.Pain013Xml;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.convention.TestBean;

/** One Payment that can't be written into a valid pain.001 is held; it no longer blocks the others. */
@SpringBootTest(properties = "rtp.payment.auto=false")
class PaymentHoldTest {

    @TestBean
    Clock clock;

    static Clock clock() {
        return Clock.fixed(Instant.parse("2026-11-28T09:00:00Z"), ZoneId.of("Europe/Brussels"));
    }

    @TempDir Path dir;

    @Autowired IngestService ingest;
    @Autowired PaymentService payments;
    @Autowired JdbcClient jdbc;

    @Test
    void aPaymentThatFailsTheXsdIsHeldAndTheRestGoOut() throws Exception {
        String msgId = "HOLD-" + UUID.randomUUID().toString().substring(0, 8);
        Path file = dir.resolve(msgId + ".xml");
        Files.writeString(file, Pain013Xml.document(msgId).withTransactions(3).xml());
        ingest.ingest(file);
        // Valid for pain.013 (BICFI) but not for pain.001.001.03 (BIC needs six letters first).
        String poisoned = instrIdOf(msgId + "-2");
        jdbc.sql("UPDATE rtp SET creditor_agent_bic = 'BNP1FRPPXXX' WHERE instr_id = :id").param("id", poisoned).update();

        payments.buildPayments();

        assertThat(rows(msgId)).containsExactlyInAnyOrder(
                msgId + "-1 IN_PAIN001 held=false",
                msgId + "-2 RTP_ACCEPTED held=true",
                msgId + "-3 IN_PAIN001 held=false");
        assertThat(jdbc.sql("SELECT case_type FROM exception_case WHERE instr_id = :id").param("id", poisoned)
                .query(String.class).list()).containsExactly("TERMINAL_ERROR");

        payments.buildPayments();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM exception_case WHERE instr_id = :id").param("id", poisoned)
                .query(Integer.class).single()).as("held RTPs are not retried").isEqualTo(1);
    }

    private String instrIdOf(String endToEndId) {
        return jdbc.sql("SELECT instr_id FROM rtp WHERE end_to_end_id = :e").param("e", endToEndId)
                .query(String.class).single();
    }

    private List<String> rows(String msgId) {
        return jdbc.sql("""
                        SELECT r.end_to_end_id, r.current_status, r.payment_hold FROM rtp r
                        JOIN inbound_document d ON d.id = r.inbound_document_id WHERE d.msg_id = :m""")
                .param("m", msgId)
                .query((rs, i) -> rs.getString(1) + " " + rs.getString(2) + " held=" + (rs.getString(3) != null))
                .list();
    }
}
