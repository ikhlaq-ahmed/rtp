package com.example.rtp.reporting;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.ingest.IngestService;
import com.example.rtp.lifecycle.RtpStatus;
import com.example.rtp.outbox.OutboxPublisher;
import com.example.rtp.outcome.OutcomeService;
import com.example.rtp.testsupport.Pain002Xml;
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

/** Plan rule 9: deltas from current_status vs last_reported_status, a new MsgId and StsId every time. */
@SpringBootTest
class DeltaReporterTest {

    static final Instant NOW = Instant.parse("2026-11-28T09:00:00Z");

    @TestBean
    Clock clock;

    static Clock clock() {
        return Clock.fixed(NOW, ZoneId.of("Europe/Brussels"));
    }

    @TempDir Path dir;

    @Autowired IngestService ingest;
    @Autowired DeltaReporter reporter;
    @Autowired ReportingStore store;
    @Autowired OutcomeService outcomes;
    @Autowired OutboxPublisher publisher;
    @Autowired JdbcClient jdbc;

    @Test
    void decisionsAreReportedOnceWithTheCreditorsReferences() throws Exception {
        String msgId = ingestTwoAcceptedOneRejected();

        reporter.report();

        List<String> reports = reportsFor(msgId);
        assertThat(reports).hasSize(1);
        assertThat(items(reports.getFirst())).containsExactlyInAnyOrder(
                "RTP_ACCEPTED ACCP null", "RTP_ACCEPTED ACCP null", "RTP_REJECTED RJCT AC04");
        String xml = payload(reports.getFirst());
        assertThat(xml).contains("<OrgnlMsgId>" + msgId + "</OrgnlMsgId>")
                .contains("<OrgnlPmtInfId>" + msgId + "-OK</OrgnlPmtInfId>", "<OrgnlPmtInfId>" + msgId + "-KO</OrgnlPmtInfId>")
                .contains("<OrgnlInstrId>CRED-" + msgId + "</OrgnlInstrId>")
                .contains("<OrgnlEndToEndId>" + msgId + "-1</OrgnlEndToEndId>")
                .contains("<AcctSvcrRef>" + instrIdOf(msgId + "-1") + "</AcctSvcrRef>");
        assertThat(rtps(msgId)).allSatisfy(r -> assertThat(r).endsWith(" due=false"));

        reporter.report();

        assertThat(reportsFor(msgId)).as("no double report").hasSize(1);
    }

    @Test
    void paymentOutcomesComeInANewReportWithNewIdsAndOnlyTheChangedRtps() throws Exception {
        String msgId = ingestTwoAcceptedOneRejected();
        reporter.report();

        settleFirstRejectSecond(msgId);
        reporter.report();

        List<String> reports = reportsFor(msgId);
        assertThat(reports).hasSize(2).doesNotHaveDuplicates();
        assertThat(items(reports.get(1))).containsExactlyInAnyOrder("SETTLED ACSC null", "PAYMENT_REJECTED RJCT AM04");
        assertThat(jdbc.sql("""
                        SELECT COUNT(*) - COUNT(DISTINCT i.sts_id) FROM status_report_item i
                        JOIN outbound_pain014 p ON p.msg_id = i.pain014_msg_id
                        JOIN inbound_document d ON d.id = p.inbound_document_id WHERE d.msg_id = :m""")
                .param("m", msgId).query(Integer.class).single()).as("a new StsId per item").isZero();

        // A stale ACTC changes no status, so there is nothing to report.
        String pain001 = pain001Of(msgId);
        outcomes.receive(Pain002Xml.report(msgId + "-S9", pain001).groupStatus("ACTC").xml());
        reporter.report();
        assertThat(reportsFor(msgId)).hasSize(2);
    }

    @Test
    void aDocumentRejectedAsAWholeGetsOneGroupLevelReport() throws Exception {
        String a = "GRP-" + UUID.randomUUID().toString().substring(0, 8);
        String b = "GRP-" + UUID.randomUUID().toString().substring(0, 8);
        ingestXml(Pain013Xml.file(
                Pain013Xml.document(a).withTransactions(2).ctrlSum("99.00"),
                Pain013Xml.document(b).withTransactions(1)));

        reporter.report();
        reporter.report();

        assertThat(reportsFor(a)).hasSize(1);
        assertThat(reportsFor(b)).hasSize(1);
        assertThat(payload(reportsFor(a).getFirst())).contains("<GrpSts>RJCT</GrpSts>", "<Cd>AM10</Cd>",
                "<OrgnlNbOfTxs>2</OrgnlNbOfTxs>").doesNotContain("<TxInfAndSts>");
        assertThat(payload(reportsFor(b).getFirst())).contains("<GrpSts>RJCT</GrpSts>", "<Cd>NARR</Cd>");
    }

    @Test
    void reportsAreDeliveredAsFileActFiles() throws Exception {
        String msgId = ingestTwoAcceptedOneRejected();
        reporter.report();
        String report = reportsFor(msgId).getFirst();

        publisher.publishDue();

        Path file = Path.of("target/test-fileact-out/pain014", report + ".xml");
        assertThat(file).exists();
        assertThat(Files.readString(file)).contains("<MsgId>" + report + "</MsgId>");
    }

    @Test
    void markingIsGuardedAgainstAConcurrentReporterAndAConcurrentChange() throws Exception {
        String msgId = ingestTwoAcceptedOneRejected();
        long doc = jdbc.sql("SELECT id FROM inbound_document WHERE msg_id = :m").param("m", msgId)
                .query(Long.class).single();
        List<ReportingStore.DueRtp> due = store.dueRtps(doc, 10);
        ReportingStore.DueRtp first = due.get(0);
        ReportingStore.DueRtp second = due.get(1);

        jdbc.sql("UPDATE rtp SET last_reported_status = 'RTP_ACCEPTED' WHERE instr_id = :id")
                .param("id", first.instrId()).update();
        assertThat(store.markReported(first, RtpStatus.RTP_ACCEPTED)).as("someone else reported it").isFalse();

        jdbc.sql("UPDATE rtp SET version = version + 1 WHERE instr_id = :id").param("id", second.instrId()).update();
        assertThat(store.markReported(second, RtpStatus.RTP_ACCEPTED)).isTrue();
        assertThat(jdbc.sql("SELECT report_due FROM rtp WHERE instr_id = :id").param("id", second.instrId())
                .query(Boolean.class).single()).as("the newer change stays due").isTrue();
    }

    /** One Document: PmtInf -OK with two RTPs (the first with the creditor's own InstrId), -KO from a closed account. */
    String ingestTwoAcceptedOneRejected() throws Exception {
        String msgId = "RPT-" + UUID.randomUUID().toString().substring(0, 8);
        ingestXml(Pain013Xml.document(msgId)
                .pmtInf(msgId + "-OK")
                .tx(Pain013Xml.Tx.of(msgId + "-1", "10.00").withCreditorInstrId("CRED-" + msgId))
                .tx(msgId + "-2", "10.00")
                .done()
                .pmtInf(msgId + "-KO").debtorIban("DE11111111111111111111").tx(msgId + "-3", "10.00").done()
                .xml());
        return msgId;
    }

    void settleFirstRejectSecond(String msgId) {
        String pain001 = pain001Of(msgId);
        String pmtInf = jdbc.sql("SELECT pmt_inf_id FROM rtp WHERE instr_id = :id").param("id", instrIdOf(msgId + "-1"))
                .query(String.class).single();
        outcomes.receive(Pain002Xml.report(msgId + "-S1", pain001).pmtInf(pmtInf)
                .tx(instrIdOf(msgId + "-1"), "ACSC")
                .tx(instrIdOf(msgId + "-2"), "RJCT", "AM04")
                .done().xml());
    }

    private void ingestXml(String xml) throws Exception {
        Path file = dir.resolve("rpt-" + System.nanoTime() + ".xml");
        Files.writeString(file, xml);
        ingest.ingest(file);
    }

    String pain001Of(String msgId) {
        return jdbc.sql("SELECT pain001_msg_id FROM rtp WHERE instr_id = :id").param("id", instrIdOf(msgId + "-1"))
                .query(String.class).single();
    }

    String instrIdOf(String endToEndId) {
        return jdbc.sql("SELECT instr_id FROM rtp WHERE end_to_end_id = :e").param("e", endToEndId)
                .query(String.class).single();
    }

    List<String> reportsFor(String documentMsgId) {
        return jdbc.sql("""
                        SELECT p.msg_id FROM outbound_pain014 p JOIN inbound_document d ON d.id = p.inbound_document_id
                        WHERE d.msg_id = :m ORDER BY p.created_at, p.msg_id""")
                .param("m", documentMsgId).query(String.class).list();
    }

    List<String> items(String reportMsgId) {
        return jdbc.sql("SELECT reported_status, reported_code, reason_code FROM status_report_item WHERE pain014_msg_id = :m")
                .param("m", reportMsgId)
                .query((rs, i) -> rs.getString(1) + " " + rs.getString(2) + " " + rs.getString(3)).list();
    }

    String payload(String reportMsgId) {
        return jdbc.sql("SELECT payload FROM outbox WHERE message_type = 'PAIN014' AND message_key = :m")
                .param("m", reportMsgId).query(String.class).single();
    }

    List<String> rtps(String documentMsgId) {
        return jdbc.sql("""
                        SELECT r.current_status, r.last_reported_status, r.report_due FROM rtp r
                        JOIN inbound_document d ON d.id = r.inbound_document_id WHERE d.msg_id = :m""")
                .param("m", documentMsgId)
                .query((rs, i) -> rs.getString(1) + " reported=" + rs.getString(2) + " due=" + rs.getBoolean(3))
                .list();
    }
}
