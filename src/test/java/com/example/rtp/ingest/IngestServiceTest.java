package com.example.rtp.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.testsupport.Pain013Xml;
import com.example.rtp.testsupport.Pain013Xml.Tx;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/** End-to-end ingest against the real Flyway schema on H2. Each test uses its own MsgIds. */
@SpringBootTest(properties = "rtp.decision.auto=false") // these tests look at RTPs before any Decision
class IngestServiceTest {

    @TempDir Path dir;

    @Autowired IngestService ingest;
    @Autowired JdbcClient jdbc;

    @Test
    void validFileBecomesReceivedRtpsWithHistory() throws IOException {
        String msgId = unique("MSG");
        Path file = write(Pain013Xml.document(msgId)
                .pmtInf("P1")
                .tx(Tx.of("E2E-1", "10.00").withCreditorInstrId("CRED-INSTR-1"))
                .tx("E2E-1", "20.00") // EndToEndId is not unique: both must be kept
                .tx("E2E-3", "30.00")
                .done().xml());

        IngestOutcome outcome = ingest.ingest(file);

        assertThat(outcome.status()).isEqualTo(InboundFileStatus.ACCEPTED);
        assertThat(fileStatus(outcome.fileId())).isEqualTo("ACCEPTED");
        List<Map<String, Object>> rtps = rows("""
                SELECT r.instr_id, r.doc_seq, r.end_to_end_id, r.orgnl_instr_id, r.orgnl_pmt_inf_id, r.amount,
                       r.currency, r.debtor_iban, r.creditor_iban, r.reqd_exctn_dt, r.current_status
                FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                WHERE d.inbound_file_id = :f ORDER BY r.doc_seq""", outcome.fileId());
        assertThat(rtps).hasSize(3);
        assertThat(rtps).extracting(r -> r.get("current_status")).containsOnly("RECEIVED");
        assertThat(rtps).extracting(r -> r.get("end_to_end_id")).containsExactly("E2E-1", "E2E-1", "E2E-3");
        assertThat(rtps).extracting(r -> r.get("instr_id")).doesNotHaveDuplicates()
                .allSatisfy(id -> assertThat((String) id).hasSize(32));
        Map<String, Object> first = rtps.getFirst();
        assertThat(first.get("orgnl_instr_id")).isEqualTo("CRED-INSTR-1");
        assertThat(first.get("orgnl_pmt_inf_id")).isEqualTo("P1");
        assertThat((BigDecimal) first.get("amount")).isEqualByComparingTo("10.00");
        assertThat(first.get("currency")).isEqualTo("EUR");
        assertThat(first.get("debtor_iban")).isEqualTo("DE89370400440532013000");
        assertThat(first.get("creditor_iban")).isEqualTo("FR1420041010050500013M02606");
        assertThat(first.get("reqd_exctn_dt").toString()).isEqualTo("2026-11-30");

        List<Map<String, Object>> history = rows("""
                SELECT h.from_status, h.to_status, h.source_msg_id FROM status_history h
                JOIN rtp r ON r.instr_id = h.instr_id JOIN inbound_document d ON d.id = r.inbound_document_id
                WHERE d.inbound_file_id = :f""", outcome.fileId());
        assertThat(history).hasSize(3).allSatisfy(h -> {
            assertThat(h.get("from_status")).isNull();
            assertThat(h.get("to_status")).isEqualTo("RECEIVED");
            assertThat(h.get("source_msg_id")).isEqualTo(msgId);
        });
    }

    @Test
    void sameFileTwiceIsRecordedAsDuplicateAndNotLoadedAgain() throws IOException {
        String xml = Pain013Xml.document(unique("MSG")).withTransactions(2).xml();
        IngestOutcome original = ingest.ingest(write(xml));

        IngestOutcome again = ingest.ingest(write(xml));

        assertThat(again.status()).isEqualTo(InboundFileStatus.REJECTED_DUPLICATE);
        assertThat(jdbc.sql("SELECT duplicate_of_file_id FROM inbound_file WHERE id = :id")
                .param("id", again.fileId()).query(Long.class).single()).isEqualTo(original.fileId());
        assertThat(exceptionTypes(again.fileId())).containsExactly("DUPLICATE_FILE");
        assertThat(rtpCount(again.fileId())).isZero();
        assertThat(rtpCount(original.fileId())).isEqualTo(2);
    }

    @Test
    void differentBytesButSameSenderAndMsgIdIsADuplicate() throws IOException {
        String msgId = unique("MSG");
        IngestOutcome original = ingest.ingest(write(Pain013Xml.document(msgId).withTransactions(1).xml()));

        IngestOutcome again = ingest.ingest(write(Pain013Xml.document(msgId).withTransactions(2).xml()));

        assertThat(again.status()).isEqualTo(InboundFileStatus.REJECTED_DUPLICATE);
        assertThat(jdbc.sql("SELECT duplicate_of_file_id FROM inbound_file WHERE id = :id")
                .param("id", again.fileId()).query(Long.class).single()).isEqualTo(original.fileId());
        assertThat(exceptionTypes(again.fileId())).containsExactly("DUPLICATE_FILE");
        assertThat(rtpCount(again.fileId())).isZero();
    }

    @Test
    void sameMsgIdFromAnotherSenderIsNotADuplicate() throws IOException {
        String msgId = unique("MSG");
        ingest.ingest(write(Pain013Xml.document(msgId).initgPtyBic("AAAAFRPPXXX").withTransactions(1).xml()));

        IngestOutcome other = ingest.ingest(write(Pain013Xml.document(msgId).initgPtyBic("BBBBFRPPXXX").withTransactions(1).xml()));

        assertThat(other.status()).isEqualTo(InboundFileStatus.ACCEPTED);
    }

    @Test
    void controlTotalsMismatchRejectsTheWholeFileAndMarksEveryDocument() throws IOException {
        String good = unique("GOOD");
        String bad = unique("BAD");
        Path file = write(Pain013Xml.file(
                Pain013Xml.document(good).withTransactions(2),
                Pain013Xml.document(bad).withTransactions(2).ctrlSum("99.99")));

        IngestOutcome outcome = ingest.ingest(file);

        assertThat(outcome.status()).isEqualTo(InboundFileStatus.REJECTED_CONTROL_TOTALS);
        assertThat(rtpCount(outcome.fileId())).isZero();
        List<Map<String, Object>> docs = rows("""
                SELECT msg_id, group_status, group_reason_code, group_reason_text FROM inbound_document
                WHERE inbound_file_id = :f ORDER BY ordinal""", outcome.fileId());
        assertThat(docs).extracting(d -> d.get("msg_id")).containsExactly(good, bad);
        assertThat(docs).extracting(d -> d.get("group_status")).containsOnly("RJCT");
        assertThat(docs.get(1).get("group_reason_code")).isEqualTo("AM10");
        assertThat(docs.get(0).get("group_reason_code")).isEqualTo("NARR");
        assertThat((String) docs.get(0).get("group_reason_text")).contains(bad);
    }

    @Test
    void schemaErrorInOneTransactionFailsOnlyThatRtp() throws IOException {
        IngestOutcome outcome = ingest.ingest(write(Pain013Xml.document(unique("MSG"))
                .pmtInf("P1")
                .tx("E2E-1", "10.00")
                .tx(Tx.of("E2E-2", "10.00").withRawPmtId("<PmtId><InstrId>NO-E2E</InstrId></PmtId>"))
                .tx(Tx.of("E2E-3", "10.00").inCurrency("USD"))
                .done().xml()));

        assertThat(outcome.status()).isEqualTo(InboundFileStatus.ACCEPTED);
        List<Map<String, Object>> rtps = rows("""
                SELECT r.doc_seq, r.current_status, r.status_reason_code FROM rtp r
                JOIN inbound_document d ON d.id = r.inbound_document_id
                WHERE d.inbound_file_id = :f ORDER BY r.doc_seq""", outcome.fileId());
        assertThat(rtps).extracting(r -> r.get("current_status") + "/" + r.get("status_reason_code"))
                .containsExactly("RECEIVED/null", "VALIDATION_FAILED/FF01", "VALIDATION_FAILED/AM03");
        assertThat(rows("""
                SELECT h.from_status, h.to_status FROM status_history h JOIN rtp r ON r.instr_id = h.instr_id
                JOIN inbound_document d ON d.id = r.inbound_document_id
                WHERE d.inbound_file_id = :f AND r.doc_seq = 1 ORDER BY h.id""", outcome.fileId()))
                .extracting(h -> h.get("from_status") + "->" + h.get("to_status"))
                .containsExactly("null->RECEIVED", "RECEIVED->VALIDATION_FAILED");
    }

    @Test
    void schemaErrorOutsideTransactionsRejectsTheFileWithAnExceptionCase() throws IOException {
        IngestOutcome outcome = ingest.ingest(write(Pain013Xml.document(unique("MSG")).withTransactions(1)
                .grpHdrExtra("<Unexpected>x</Unexpected>").xml()));

        assertThat(outcome.status()).isEqualTo(InboundFileStatus.REJECTED_SCHEMA);
        assertThat(jdbc.sql("SELECT rejection_reason FROM inbound_file WHERE id = :id")
                .param("id", outcome.fileId()).query(String.class).single()).contains("Unexpected");
        assertThat(exceptionTypes(outcome.fileId())).containsExactly("TERMINAL_ERROR");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM inbound_document WHERE inbound_file_id = :id")
                .param("id", outcome.fileId()).query(Integer.class).single()).isZero();
    }

    @Test
    void redeliveryOfAFileWhoseIngestCrashedResumesItInsteadOfCallingItADuplicate() throws IOException {
        Path file = write(Pain013Xml.document(unique("MSG")).withTransactions(3).xml());
        // Simulate a crash right after registration: file row + fingerprint exist, nothing else.
        String sha = com.example.rtp.shared.Sha256.hex(file);
        jdbc.sql("""
                INSERT INTO inbound_file (file_name, sha256, received_at, status)
                VALUES ('crashed.xml', :sha, '2026-11-28T08:00:00', 'RECEIVED')""").param("sha", sha).update();
        long crashedId = jdbc.sql("SELECT id FROM inbound_file WHERE sha256 = :sha").param("sha", sha)
                .query(Long.class).single();
        jdbc.sql("INSERT INTO file_fingerprint (sha256, inbound_file_id) VALUES (:sha, :id)")
                .param("sha", sha).param("id", crashedId).update();

        IngestOutcome outcome = ingest.ingest(file);

        assertThat(outcome).isEqualTo(new IngestOutcome(crashedId, InboundFileStatus.ACCEPTED));
        assertThat(rtpCount(crashedId)).isEqualTo(3);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM inbound_file WHERE sha256 = :sha").param("sha", sha)
                .query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void aRecoveredFileThatHadAlreadyFinishedIsNeitherADuplicateNorAnExceptionCase() throws IOException {
        // Found by killing the service between "file accepted" and "file archived": on restart the same file
        // came back and was rejected as a duplicate of itself, with a DUPLICATE_FILE case.
        Path file = write(Pain013Xml.document(unique("MSG")).withTransactions(2).xml());
        IngestOutcome first = ingest.ingest(file);
        String sha = com.example.rtp.shared.Sha256.hex(file);
        int casesBefore = jdbc.sql("SELECT COUNT(*) FROM exception_case").query(Integer.class).single();

        IngestOutcome again = ingest.ingestRecovered(file);

        assertThat(again).isEqualTo(first);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM inbound_file WHERE sha256 = :sha").param("sha", sha)
                .query(Integer.class).single()).as("no second registration").isEqualTo(1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM exception_case").query(Integer.class).single()).isEqualTo(casesBefore);
    }

    @Test
    void aCreditorResendOfTheSameBytesIsStillADuplicate() throws IOException {
        Path file = write(Pain013Xml.document(unique("MSG")).withTransactions(2).xml());
        ingest.ingest(file);

        assertThat(ingest.ingest(file).status()).isEqualTo(InboundFileStatus.REJECTED_DUPLICATE);
    }

    @Test
    void loadsAMultiChunkFileCompletely() throws IOException {
        IngestOutcome outcome = ingest.ingest(write(Pain013Xml.file(
                Pain013Xml.document(unique("BIG-A")).withTransactions(734),
                Pain013Xml.document(unique("BIG-B")).withTransactions(500))));

        assertThat(outcome.status()).isEqualTo(InboundFileStatus.ACCEPTED);
        assertThat(rtpCount(outcome.fileId())).isEqualTo(1234);
    }

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private Path write(String xml) throws IOException {
        Path file = dir.resolve("in-" + System.nanoTime() + ".xml");
        Files.writeString(file, xml);
        return file;
    }

    private String fileStatus(long fileId) {
        return jdbc.sql("SELECT status FROM inbound_file WHERE id = :id").param("id", fileId).query(String.class).single();
    }

    private int rtpCount(long fileId) {
        return jdbc.sql("""
                SELECT COUNT(*) FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                WHERE d.inbound_file_id = :id""").param("id", fileId).query(Integer.class).single();
    }

    private List<String> exceptionTypes(long fileId) {
        return jdbc.sql("SELECT case_type FROM exception_case WHERE inbound_file_id = :id")
                .param("id", fileId).query(String.class).list();
    }

    private List<Map<String, Object>> rows(String sql, long fileId) {
        return jdbc.sql(sql).param("f", fileId).query().listOfRows().stream()
                .map(IngestServiceTest::lower).toList();
    }

    private static Map<String, Object> lower(Map<String, Object> row) {
        Map<String, Object> out = new java.util.HashMap<>();
        row.forEach((k, v) -> out.put(k.toLowerCase(), v));
        return out;
    }
}
