package com.example.rtp.testsupport;

import com.example.rtp.lifecycle.RtpState;
import com.example.rtp.lifecycle.RtpStatus;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Inserts minimal valid rows straight into the schema, so tests can start from any state. */
public final class RtpFixtures {

    private static final AtomicLong SEQ = new AtomicLong();
    private static final LocalDateTime T0 = LocalDateTime.of(2026, 11, 28, 9, 0);

    private final JdbcClient jdbc;

    public RtpFixtures(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long inboundDocument() {
        long n = SEQ.incrementAndGet();
        jdbc.sql("""
                INSERT INTO inbound_file (file_name, sha256, received_at, status)
                VALUES (:name, :sha, :at, 'ACCEPTED')""")
                .param("name", "fixture-" + n + ".xml")
                .param("sha", String.format("%064d", n))
                .param("at", T0)
                .update();
        long fileId = jdbc.sql("SELECT id FROM inbound_file WHERE file_name = :name")
                .param("name", "fixture-" + n + ".xml").query(Long.class).single();
        jdbc.sql("""
                INSERT INTO inbound_document (inbound_file_id, ordinal, msg_id, initg_pty_key, cre_dt_tm, nb_of_txs, ctrl_sum)
                VALUES (:file, 0, :msg, 'FIXTURE', :at, 1, 10.00)""")
                .param("file", fileId)
                .param("msg", "DOC-" + n)
                .param("at", T0)
                .update();
        return jdbc.sql("SELECT id FROM inbound_document WHERE msg_id = :msg")
                .param("msg", "DOC-" + n).query(Long.class).single();
    }

    public void rtp(String instrId, RtpStatus status) {
        rtp(instrId, new RtpState(status, null));
    }

    public void rtp(String instrId, RtpState state) {
        rtpInDocument(instrId, state, inboundDocument());
    }

    /** A 10.00 EUR RTP in an existing Document, after the ones already there. */
    public void rtpInDocument(String instrId, RtpState state, long documentId) {
        int seq = jdbc.sql("SELECT COUNT(*) FROM rtp WHERE inbound_document_id = :doc")
                .param("doc", documentId).query(Integer.class).single();
        jdbc.sql("""
                INSERT INTO rtp (instr_id, inbound_document_id, doc_seq, orgnl_pmt_inf_id, end_to_end_id,
                                 amount, currency, debtor_iban, creditor_iban, creditor_name,
                                 reqd_exctn_dt, current_status, timed_out_from, created_at, updated_at)
                VALUES (:id, :doc, :seq, 'PMTINF-1', :id, :amount, 'EUR', 'DE89370400440532013000',
                        'FR1420041010050500013M02606', 'Creditor Ltd', :date, :status, :origin, :at, :at)""")
                .param("id", instrId)
                .param("doc", documentId)
                .param("seq", seq)
                .param("amount", new BigDecimal("10.00"))
                .param("date", LocalDate.of(2026, 11, 30))
                .param("status", state.status().name())
                .param("origin", state.timedOutFrom() == null ? null : state.timedOutFrom().name())
                .param("at", T0)
                .update();
    }

    /**
     * An RTP already sent as a Payment: in pain.001 {@code pain001MsgId}, PmtInf {@code pmtInfId}, with
     * EndToEndId = instrId. The pain.001 and PmtInf rows are created on first use.
     */
    public void rtpInPayment(String instrId, RtpState state, String pain001MsgId, String pmtInfId) {
        jdbc.sql("""
                INSERT INTO outbound_pain001 (msg_id, nb_of_txs, ctrl_sum, created_at)
                SELECT :id, 1, 10.00, :at WHERE NOT EXISTS (SELECT 1 FROM outbound_pain001 WHERE msg_id = :id)""")
                .param("id", pain001MsgId).param("at", T0).update();
        jdbc.sql("""
                INSERT INTO outbound_pmt_inf (pmt_inf_id, pain001_msg_id, debtor_iban, reqd_exctn_dt, service_level,
                                              nb_of_txs, ctrl_sum)
                SELECT :id, :msg, 'DE89370400440532013000', :date, 'SEPA', 1, 10.00
                WHERE NOT EXISTS (SELECT 1 FROM outbound_pmt_inf WHERE pmt_inf_id = :id)""")
                .param("id", pmtInfId).param("msg", pain001MsgId).param("date", LocalDate.of(2026, 11, 30)).update();
        rtp(instrId, state);
        jdbc.sql("UPDATE rtp SET pain001_msg_id = :msg, pmt_inf_id = :pmtInf WHERE instr_id = :id")
                .param("msg", pain001MsgId).param("pmtInf", pmtInfId).param("id", instrId).update();
    }

    public long fileOfDocument(long documentId) {
        return jdbc.sql("SELECT inbound_file_id FROM inbound_document WHERE id = :doc")
                .param("doc", documentId).query(Long.class).single();
    }

    public RtpState state(String instrId) {
        return jdbc.sql("SELECT current_status, timed_out_from FROM rtp WHERE instr_id = :id")
                .param("id", instrId)
                .query((rs, i) -> {
                    String origin = rs.getString("timed_out_from");
                    return new RtpState(RtpStatus.valueOf(rs.getString("current_status")),
                            origin == null ? null : RtpStatus.valueOf(origin));
                })
                .single();
    }

    public int version(String instrId) {
        return jdbc.sql("SELECT version FROM rtp WHERE instr_id = :id")
                .param("id", instrId).query(Integer.class).single();
    }
}
