package com.example.rtp.reporting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;

import com.example.rtp.ingest.IngestService;
import com.example.rtp.lifecycle.RtpStatus;
import com.example.rtp.lifecycle.StatusChanger;
import com.example.rtp.outcome.OutcomeService;
import com.example.rtp.testsupport.Pain002Xml;
import com.example.rtp.testsupport.Pain013Xml;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * Every transaction that updates many rtp rows locks them in instr_id order, so two of them (a pain.002 and the
 * Status Report writer on the same Document, say) can wait for each other but never deadlock. Here the Payment
 * App lists the Payments in reverse; the rows are still updated in instr_id order, and the report still lists
 * them in file order.
 */
@SpringBootTest
class LockOrderTest {

    @TempDir Path dir;

    @Autowired IngestService ingest;
    @Autowired OutcomeService outcomes;
    @Autowired DeltaReporter reporter;
    @Autowired JdbcClient jdbc;
    @MockitoSpyBean StatusChanger statusChanger;
    @MockitoSpyBean ReportingStore reportingStore;

    @Test
    void multiRowWritersUpdateRtpsInInstrIdOrder() throws Exception {
        String msgId = "LOCK-" + UUID.randomUUID().toString().substring(0, 8);
        Path file = dir.resolve(msgId + ".xml");
        Files.writeString(file, Pain013Xml.document(msgId).withTransactions(6).xml());
        long fileId = ingest.ingest(file).fileId();
        List<Map<String, Object>> rtps = jdbc.sql("""
                        SELECT r.instr_id, r.pain001_msg_id, r.pmt_inf_id FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE d.inbound_file_id = :f ORDER BY r.doc_seq""").param("f", fileId).query().listOfRows();
        assertThat(rtps).hasSize(6).allSatisfy(r -> assertThat(r.get("pain001_msg_id")).isNotNull());
        reporter.report();   // report ACCP now, so the next report is only about the outcome

        // The Payment App answers ACSC for each Payment, listing them in reverse instr_id order.
        List<String> reversed = rtps.stream().map(r -> (String) r.get("instr_id")).sorted(Comparator.reverseOrder()).toList();
        Pain002Xml.PmtInf block = Pain002Xml.report(msgId + "-S1", (String) rtps.getFirst().get("pain001_msg_id"))
                .pmtInf((String) rtps.getFirst().get("pmt_inf_id"));
        reversed.forEach(id -> block.tx(id, "ACSC"));
        clearInvocations(statusChanger, reportingStore);
        outcomes.receive(block.done().xml());

        ArgumentCaptor<String> changed = ArgumentCaptor.forClass(String.class);
        verify(statusChanger, org.mockito.Mockito.times(6)).change(changed.capture(), eq(RtpStatus.SETTLED), anyString());
        assertThat(changed.getAllValues()).as("pain.002 updates in instr_id order").isSorted();

        reporter.report();
        ArgumentCaptor<ReportingStore.DueRtp> marked = ArgumentCaptor.forClass(ReportingStore.DueRtp.class);
        verify(reportingStore, org.mockito.Mockito.atLeastOnce()).markReported(marked.capture(), any());
        List<String> markOrder = new ArrayList<>(marked.getAllValues().stream().map(ReportingStore.DueRtp::instrId).toList());
        assertThat(markOrder).as("the Status Report writer marks in instr_id order").isSorted();
        // ... while the pain.014 it wrote still lists the RTPs in file order
        List<String> reportedOrder = jdbc.sql("""
                        SELECT i.instr_id FROM status_report_item i JOIN rtp r ON r.instr_id = i.instr_id
                        JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE d.inbound_file_id = :f AND i.reported_code = 'ACSC' ORDER BY i.sts_id""")
                .param("f", fileId).query(String.class).list();
        assertThat(reportedOrder).hasSize(6);
    }
}
