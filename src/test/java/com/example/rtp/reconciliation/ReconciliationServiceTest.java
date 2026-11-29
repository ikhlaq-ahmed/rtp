package com.example.rtp.reconciliation;

import static com.example.rtp.lifecycle.RtpStatus.SETTLED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.rtp.ingest.IngestOutcome;
import com.example.rtp.ingest.IngestService;
import com.example.rtp.lifecycle.RtpState;
import com.example.rtp.outcome.OutcomeService;
import com.example.rtp.testsupport.Pain002Xml;
import com.example.rtp.testsupport.Pain013Xml;
import com.example.rtp.testsupport.RtpFixtures;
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
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

/** Reconciliation end to end: ingest, Decisions, pain.001, pain.002, then the equation per file. */
@SpringBootTest
@AutoConfigureMockMvc
class ReconciliationServiceTest {

    static final Instant NOW = Instant.parse("2026-11-28T09:00:00Z");

    @TestBean
    Clock clock;

    static Clock clock() {
        return Clock.fixed(NOW, ZoneId.of("Europe/Brussels"));
    }

    @TempDir Path dir;

    @Autowired IngestService ingest;
    @Autowired OutcomeService outcomes;
    @Autowired ReconciliationService reconciliation;
    @Autowired JdbcClient jdbc;
    @Autowired MockMvc mvc;
    @Autowired TransactionTemplate tx;

    @Test
    void aFileReconcilesAsItsRtpsReachFinalStatuses() throws Exception {
        // 3 x 10.00 from an open account, 1 x 25.00 from a closed one (rejected by the Decision, AC04).
        String msgId = "REC-" + UUID.randomUUID().toString().substring(0, 8);
        String xml = Pain013Xml.document(msgId)
                .pmtInf(msgId + "-OK").tx(msgId + "-1", "10.00").tx(msgId + "-2", "10.00").tx(msgId + "-3", "10.00").done()
                .pmtInf(msgId + "-KO").debtorIban("DE11111111111111111111").tx(msgId + "-4", "25.00").done()
                .xml();
        long fileId = ingest(xml).fileId();

        mvc.perform(get("/files/{id}/reconciliation", fileId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.received").value(4))
                .andExpect(jsonPath("$.declaredAmount").value(55.00))
                .andExpect(jsonPath("$.countCheck").value("BALANCED"))
                .andExpect(jsonPath("$.amountCheck").value("BALANCED"))
                .andExpect(jsonPath("$.buckets.PENDING.count").value(3))
                .andExpect(jsonPath("$.buckets.RTP_REJECTED.count").value(1))
                .andExpect(jsonPath("$.buckets.RTP_REJECTED.amount").value(25.00))
                .andExpect(jsonPath("$.complete").value(false));

        // The Payment App settles two Payments and rejects one.
        List<Map<String, Object>> sent = jdbc.sql("""
                        SELECT r.instr_id, r.pain001_msg_id, r.pmt_inf_id FROM rtp r
                        JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE d.inbound_file_id = :f AND r.pain001_msg_id IS NOT NULL ORDER BY r.doc_seq""")
                .param("f", fileId).query().listOfRows();
        assertThat(sent).hasSize(3);
        String pain001 = (String) value(sent.getFirst(), "pain001_msg_id");
        String pmtInf = (String) value(sent.getFirst(), "pmt_inf_id");
        outcomes.receive(Pain002Xml.report(msgId + "-S1", pain001).groupStatus("ACSC")
                .pmtInf(pmtInf).tx((String) value(sent.get(2), "instr_id"), "RJCT", "AM04").done()
                .xml());

        Map<String, Object> snapshot = jdbc.sql("SELECT * FROM file_reconciliation WHERE inbound_file_id = :f")
                .param("f", fileId).query().singleRow();
        assertThat(value(snapshot, "settled_count")).isEqualTo(2);
        assertThat(value(snapshot, "payment_rejected_count")).isEqualTo(1);
        assertThat(value(snapshot, "rtp_rejected_count")).isEqualTo(1);
        assertThat(value(snapshot, "pending_count")).isEqualTo(0);
        assertThat(value(snapshot, "complete")).isEqualTo(true);

        mvc.perform(get("/files/{id}/reconciliation", fileId))
                .andExpect(jsonPath("$.buckets.SETTLED.count").value(2))
                .andExpect(jsonPath("$.settledAmount").value(20.00))
                .andExpect(jsonPath("$.buckets.PAYMENT_REJECTED.amount").value(10.00))
                .andExpect(jsonPath("$.amountDifference").value(0.0))
                .andExpect(jsonPath("$.complete").value(true));
    }

    @Test
    void aBreakOpensOneCaseAndClosesWhenTheFileBalancesAgain() {
        RtpFixtures fixtures = new RtpFixtures(jdbc);
        long doc = fixtures.inboundDocument(); // declares 1 x 10.00, but no RTP is stored yet
        long fileId = fixtures.fileOfDocument(doc);

        Reconciliation broken = reconciliation.refresh(fileId).orElseThrow();
        reconciliation.refresh(fileId);

        assertThat(broken.countCheck()).isEqualTo(Reconciliation.Check.UNBALANCED);
        assertThat(broken.countDifference()).isEqualTo(1);
        assertThat(breakCases(fileId)).containsExactly("open");

        tx.executeWithoutResult(s -> fixtures.rtpInDocument("REC-" + UUID.randomUUID().toString().substring(0, 8),
                RtpState.of(SETTLED), doc));
        Reconciliation fixed = reconciliation.refresh(fileId).orElseThrow();

        assertThat(fixed.balanced()).isTrue();
        assertThat(fixed.complete()).isTrue();
        assertThat(breakCases(fileId)).containsExactly("closed");
        assertThat(jdbc.sql("SELECT complete FROM file_reconciliation WHERE inbound_file_id = :f").param("f", fileId)
                .query(Boolean.class).single()).isTrue();
    }

    @Test
    void reconcilingByHandSavesTheSnapshotAndOpensTheBreak() throws Exception {
        RtpFixtures fixtures = new RtpFixtures(jdbc);
        long fileId = fixtures.fileOfDocument(fixtures.inboundDocument()); // declares 1 x 10.00, no RTP stored

        mvc.perform(post("/files/{id}/reconciliation", fileId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.countCheck").value("UNBALANCED"))
                .andExpect(jsonPath("$.countDifference").value(1));

        assertThat(jdbc.sql("SELECT count_check FROM file_reconciliation WHERE inbound_file_id = :f").param("f", fileId)
                .query(String.class).single()).isEqualTo("UNBALANCED");
        assertThat(breakCases(fileId)).containsExactly("open");
        mvc.perform(post("/files/{id}/reconciliation", 987_654_321L)).andExpect(status().isNotFound());
    }

    @Test
    void unknownFileIs404() throws Exception {
        mvc.perform(get("/files/{id}/reconciliation", 987_654_321L)).andExpect(status().isNotFound());
    }

    private IngestOutcome ingest(String xml) throws Exception {
        Path file = dir.resolve("rec-" + System.nanoTime() + ".xml");
        Files.writeString(file, xml);
        return ingest.ingest(file);
    }

    private List<String> breakCases(long fileId) {
        return jdbc.sql("""
                        SELECT closed_at FROM exception_case
                        WHERE case_type = 'RECONCILIATION_BREAK' AND inbound_file_id = :f ORDER BY id""")
                .param("f", fileId).query((rs, i) -> rs.getTimestamp(1) == null ? "open" : "closed").list();
    }

    private static Object value(Map<String, Object> row, String column) {
        return row.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(column))
                .map(Map.Entry::getValue).findFirst().orElse(null);
    }
}
