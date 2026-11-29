package com.example.rtp.decision;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.ingest.IngestOutcome;
import com.example.rtp.ingest.IngestService;
import com.example.rtp.testsupport.Pain013Xml;
import com.example.rtp.testsupport.Pain013Xml.Tx;
import com.example.rtp.testsupport.RtpFixtures;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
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
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ingest a file and check the automatic Decisions. The clock is fixed at 2026-11-28 10:00 Brussels
 * (before the 15:00 cut-off); test accounts are configured in src/test/resources/config.
 */
@SpringBootTest(properties = "rtp.payment.auto=false") // assert Decisions before payments are built
class DecisionServiceTest {

    static final Instant NOW = Instant.parse("2026-11-28T09:00:00Z");

    @TestBean
    Clock clock;

    static Clock clock() {
        return Clock.fixed(NOW, ZoneId.of("Europe/Brussels"));
    }

    @TempDir Path dir;

    @Autowired IngestService ingest;
    @Autowired DecisionService decisions;
    @Autowired JdbcClient jdbc;
    @Autowired TransactionTemplate tx;

    @Test
    void validRtpsAreAcceptedWithTheirEffectiveExecutionDate() throws IOException {
        String msgId = unique();
        IngestOutcome outcome = ingest(Pain013Xml.document(msgId).withTransactions(2).xml());

        assertThat(rtps(outcome)).allSatisfy(r -> {
            assertThat(r.get("current_status")).isEqualTo("RTP_ACCEPTED");
            assertThat(r.get("exctn_dt").toString()).isEqualTo("2026-11-30");
            assertThat(r.get("status_reason_code")).isNull();
        });
        assertThat(jdbc.sql("""
                        SELECT h.from_status, h.to_status, h.source_msg_id FROM status_history h
                        JOIN rtp r ON r.instr_id = h.instr_id JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE d.inbound_file_id = :f AND h.to_status = 'RTP_ACCEPTED'""")
                .param("f", outcome.fileId()).query().listOfRows())
                .hasSize(2)
                .allSatisfy(h -> assertThat(lower(h)).containsEntry("from_status", "RECEIVED").containsEntry("source_msg_id", msgId));
    }

    @Test
    void ruleFailuresAreRejectedWithTheirReasonCode() throws IOException {
        IngestOutcome outcome = ingest(Pain013Xml.document(unique())
                .pmtInf("CLOSED").debtorIban("DE11111111111111111111").tx("E2E-1", "10.00").done()
                .pmtInf("UNKNOWN").debtorIban("NL91ABNA0417164300").tx("E2E-2", "10.00").done()
                .pmtInf("TOO-BIG").tx("E2E-3", "60000.00").done()
                .xml());

        assertThat(rtps(outcome)).extracting(r -> r.get("current_status") + "/" + r.get("status_reason_code"))
                .containsExactly("RTP_REJECTED/AC04", "RTP_REJECTED/AC01", "RTP_REJECTED/AM02");
        assertThat(rtps(outcome)).allSatisfy(r -> assertThat((String) r.get("status_reason_text")).isNotBlank());
    }

    @Test
    void secondActiveRtpWithSameCreditorEndToEndIdAndAmountIsADuplicate() throws IOException {
        String e2e = unique();
        IngestOutcome outcome = ingest(Pain013Xml.document(unique()).pmtInf("P1")
                .tx(e2e, "25.00")
                .tx(e2e, "25.00")
                .tx(e2e, "26.00") // different amount: not a duplicate
                .done().xml());

        assertThat(rtps(outcome)).extracting(r -> r.get("current_status") + "/" + r.get("status_reason_code"))
                .containsExactly("RTP_ACCEPTED/null", "RTP_REJECTED/AM05", "RTP_ACCEPTED/null");
    }

    @Test
    void duplicateDetectionSpansFiles() throws IOException {
        String e2e = "E2E-" + UUID.randomUUID().toString().substring(0, 8);
        ingest(Pain013Xml.document(unique()).pmtInf("P1").tx(e2e, "42.00").done().xml());

        IngestOutcome second = ingest(Pain013Xml.document(unique()).pmtInf("P1").tx(e2e, "42.00").done().xml());

        assertThat(rtps(second)).extracting(r -> r.get("status_reason_code")).containsExactly("AM05");
    }

    @Test
    void pastExecutionDateBeforeCutOffMovesToToday() throws IOException {
        IngestOutcome outcome = ingest(Pain013Xml.document(unique())
                .pmtInf("P1").reqdExctnDt("2026-11-20").tx(unique(), "10.00").done().xml());

        assertThat(rtps(outcome)).singleElement().satisfies(r -> {
            assertThat(r.get("current_status")).isEqualTo("RTP_ACCEPTED");
            assertThat(r.get("exctn_dt").toString()).isEqualTo("2026-11-28");
        });
    }

    @Test
    void validationFailuresAreNotDecided() throws IOException {
        IngestOutcome outcome = ingest(Pain013Xml.document(unique()).pmtInf("P1")
                .tx(Tx.of("E2E-1", "10.00").inCurrency("USD")).done().xml());

        assertThat(rtps(outcome)).extracting(r -> r.get("current_status")).containsExactly("VALIDATION_FAILED");
    }

    @Test
    void decidingAFileAgainChangesNothing() throws IOException {
        IngestOutcome outcome = ingest(Pain013Xml.document(unique()).withTransactions(3).xml());

        assertThat(decisions.decideFile(outcome.fileId())).isZero();
    }

    @Test
    void sweeperDecidesRtpsThatWereLeftReceived() {
        RtpFixtures fixtures = new RtpFixtures(jdbc);
        String instrId = "SWEEP-" + UUID.randomUUID().toString().substring(0, 8);
        tx.executeWithoutResult(s -> fixtures.rtp(instrId, com.example.rtp.lifecycle.RtpStatus.RECEIVED));

        int decided = decisions.decideStale(Duration.ZERO);

        assertThat(decided).isGreaterThanOrEqualTo(1);
        assertThat(fixtures.state(instrId).status()).isEqualTo(com.example.rtp.lifecycle.RtpStatus.RTP_ACCEPTED);
    }

    private IngestOutcome ingest(String xml) throws IOException {
        Path file = dir.resolve("in-" + System.nanoTime() + ".xml");
        Files.writeString(file, xml);
        return ingest.ingest(file);
    }

    private List<Map<String, Object>> rtps(IngestOutcome outcome) {
        return jdbc.sql("""
                        SELECT r.current_status, r.status_reason_code, r.status_reason_text, r.exctn_dt
                        FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE d.inbound_file_id = :f ORDER BY r.doc_seq""")
                .param("f", outcome.fileId()).query().listOfRows().stream().map(DecisionServiceTest::lower).toList();
    }

    private static String unique() {
        return "DEC-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static Map<String, Object> lower(Map<String, Object> row) {
        Map<String, Object> out = new java.util.HashMap<>();
        row.forEach((k, v) -> out.put(k.toLowerCase(), v));
        return out;
    }
}
