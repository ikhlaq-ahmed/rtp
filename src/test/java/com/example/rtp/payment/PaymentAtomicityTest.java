package com.example.rtp.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;

import com.example.rtp.ingest.IngestOutcome;
import com.example.rtp.ingest.IngestService;
import com.example.rtp.outbox.OutboxWriter;
import com.example.rtp.testsupport.Pain013Xml;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** Rule 5: the status change, the pain.001 tables and the outbox row commit together or not at all. */
@SpringBootTest(properties = "rtp.payment.auto=false")
class PaymentAtomicityTest {

    @TestBean
    Clock clock;

    static Clock clock() {
        return Clock.fixed(Instant.parse("2026-11-28T09:00:00Z"), ZoneId.of("Europe/Brussels"));
    }

    @MockitoBean OutboxWriter outbox;

    @TempDir Path dir;

    @Autowired IngestService ingest;
    @Autowired PaymentService payments;
    @Autowired JdbcClient jdbc;

    @Test
    void ifTheOutboxWriteFailsNothingElseIsCommitted() throws Exception {
        Path file = dir.resolve("in.xml");
        Files.writeString(file, Pain013Xml.document("ATOM-" + UUID.randomUUID().toString().substring(0, 8)).withTransactions(2).xml());
        IngestOutcome outcome = ingest.ingest(file);
        doThrow(new IllegalStateException("outbox down")).when(outbox).enqueue(anyString(), anyString(), anyString(), anyString(), any());
        int pain001Before = jdbc.sql("SELECT COUNT(*) FROM outbound_pain001").query(Integer.class).single();
        int pmtInfBefore = jdbc.sql("SELECT COUNT(*) FROM outbound_pmt_inf").query(Integer.class).single();

        assertThatThrownBy(() -> payments.buildPayments()).hasMessageContaining("outbox down");

        assertThat(jdbc.sql("""
                        SELECT r.current_status FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE d.inbound_file_id = :f""").param("f", outcome.fileId()).query(String.class).list())
                .containsOnly("RTP_ACCEPTED");
        assertThat(jdbc.sql("""
                        SELECT COUNT(*) FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE d.inbound_file_id = :f AND (r.pain001_msg_id IS NOT NULL OR r.pmt_inf_id IS NOT NULL)""")
                .param("f", outcome.fileId()).query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM outbound_pain001").query(Integer.class).single()).isEqualTo(pain001Before);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM outbound_pmt_inf").query(Integer.class).single()).isEqualTo(pmtInfBefore);
    }
}
