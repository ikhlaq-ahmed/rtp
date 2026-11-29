package com.example.rtp.payment;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class PaymentStore {

    private final JdbcClient jdbc;
    private final NamedParameterJdbcTemplate named;

    PaymentStore(JdbcClient jdbc, NamedParameterJdbcTemplate named) {
        this.jdbc = jdbc;
        this.named = named;
    }

    /**
     * Accepted RTPs not yet in a pain.001, in file order, including those that timed out waiting (ADR-0002:
     * TIMED_OUT is recoverable). A missing service level gets the default.
     */
    List<PaymentLine> acceptedLines(int limit, String defaultServiceLevel) {
        return jdbc.sql("""
                        SELECT instr_id, end_to_end_id, amount, debtor_iban, exctn_dt, service_level, local_instrument,
                               debtor_name, creditor_name, creditor_iban, creditor_agent_bic, rmt_inf_ustrd, rmt_inf_cdtr_ref
                        FROM rtp
                        WHERE (current_status = 'RTP_ACCEPTED' OR (current_status = 'TIMED_OUT' AND timed_out_from = 'RTP_ACCEPTED'))
                          AND pain001_msg_id IS NULL AND payment_hold IS NULL
                        ORDER BY inbound_document_id, doc_seq
                        OFFSET 0 ROWS FETCH NEXT :limit ROWS ONLY""")
                .param("limit", limit)
                .query((rs, i) -> new PaymentLine(
                        rs.getString("instr_id"),
                        rs.getString("end_to_end_id"),
                        rs.getBigDecimal("amount"),
                        new PaymentGroupKey(
                                rs.getString("debtor_iban"),
                                rs.getDate("exctn_dt").toLocalDate(),
                                rs.getString("service_level") != null ? rs.getString("service_level") : defaultServiceLevel,
                                rs.getString("local_instrument")),
                        rs.getString("debtor_name"),
                        rs.getString("creditor_name"),
                        rs.getString("creditor_iban"),
                        rs.getString("creditor_agent_bic"),
                        rs.getString("rmt_inf_ustrd"),
                        rs.getString("rmt_inf_cdtr_ref")))
                .list();
    }

    void insertFile(PlannedFile file, LocalDateTime now) {
        jdbc.sql("INSERT INTO outbound_pain001 (msg_id, nb_of_txs, ctrl_sum, created_at) VALUES (:id, :nb, :sum, :now)")
                .param("id", file.msgId()).param("nb", file.nbOfTxs()).param("sum", file.ctrlSum()).param("now", now)
                .update();
        for (PlannedPmtInf p : file.pmtInfs()) {
            jdbc.sql("""
                            INSERT INTO outbound_pmt_inf (pmt_inf_id, pain001_msg_id, debtor_iban, reqd_exctn_dt,
                                                          service_level, nb_of_txs, ctrl_sum)
                            VALUES (:id, :file, :iban, :dt, :svc, :nb, :sum)""")
                    .param("id", p.pmtInfId()).param("file", file.msgId()).param("iban", p.key().debtorIban())
                    .param("dt", p.key().executionDate()).param("svc", p.key().serviceLevel())
                    .param("nb", p.nbOfTxs()).param("sum", p.ctrlSum())
                    .update();
        }
    }

    /** Keeps an accepted RTP out of pain.001 planning until someone clears payment_hold. */
    void hold(String instrId, String reason) {
        jdbc.sql("UPDATE rtp SET payment_hold = :reason WHERE instr_id = :id")
                .param("reason", com.example.rtp.shared.Text.clip(reason, 400)).param("id", instrId).update();
    }

    /** Links each RTP to its file and block; fails if one was already linked (guards double inclusion). */
    void link(PlannedFile file) {
        // instr_id order: the lock order of every multi-row writer of rtp (no deadlock with pain.002 or reports)
        SqlParameterSource[] rows = file.pmtInfs().stream()
                .flatMap(p -> p.lines().stream().map(l -> new MapSqlParameterSource()
                        .addValue("file", file.msgId()).addValue("block", p.pmtInfId()).addValue("id", l.instrId())))
                .sorted(java.util.Comparator.comparing(r -> (String) r.getValue("id")))
                .toArray(SqlParameterSource[]::new);
        int[] updated = named.batchUpdate("""
                UPDATE rtp SET pain001_msg_id = :file, pmt_inf_id = :block
                WHERE instr_id = :id AND pain001_msg_id IS NULL""", rows);
        for (int i = 0; i < updated.length; i++) {
            if (updated[i] != 1) {
                throw new IllegalStateException("RTP " + rows[i].getValue("id") + " is already in a pain.001");
            }
        }
    }
}
