package com.example.rtp.outcome;

import com.example.rtp.outcome.ResolvedOutcome.Level;
import com.example.rtp.shared.Text;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class Pain002Store {

    /** One payment_outcome row. */
    record Item(String instrId, Level level, String orgnlPmtInfId, String orgnlInstrId, String orgnlEndToEndId,
                String stsId, StatusInfo status, OutcomeResult result) {
    }

    private final JdbcClient jdbc;
    private final NamedParameterJdbcTemplate named;

    Pain002Store(JdbcClient jdbc, NamedParameterJdbcTemplate named) {
        this.jdbc = jdbc;
        this.named = named;
    }

    boolean exists(String msgId) {
        return jdbc.sql("SELECT COUNT(*) FROM inbound_pain002 WHERE msg_id = :id")
                .param("id", msgId).query(Integer.class).single() > 0;
    }

    /** Claims the MsgId; a concurrent or earlier claim fails with DuplicateKeyException. */
    void insertMessage(String msgId, String orgnlMsgId, LocalDateTime receivedAt, String payload, String result) {
        jdbc.sql("""
                        INSERT INTO inbound_pain002 (msg_id, orgnl_msg_id, received_at, payload, result)
                        VALUES (:id, :orgnl, :at, :payload, :result)""")
                .param("id", msgId)
                .param("orgnl", orgnlMsgId)
                .param("at", receivedAt)
                .param("payload", payload)
                .param("result", result)
                .update();
    }

    void setResult(String msgId, String result) {
        jdbc.sql("UPDATE inbound_pain002 SET result = :result WHERE msg_id = :id")
                .param("result", result).param("id", msgId).update();
    }

    boolean pain001Exists(String msgId) {
        return jdbc.sql("SELECT COUNT(*) FROM outbound_pain001 WHERE msg_id = :id")
                .param("id", msgId).query(Integer.class).single() > 0;
    }

    List<PaymentRef> paymentsOf(String pain001MsgId) {
        return jdbc.sql("SELECT instr_id, pmt_inf_id, end_to_end_id FROM rtp WHERE pain001_msg_id = :id")
                .param("id", pain001MsgId)
                .query((rs, i) -> new PaymentRef(rs.getString("instr_id"), rs.getString("pmt_inf_id"),
                        rs.getString("end_to_end_id")))
                .list();
    }

    /** The reason that came with an applied Payment Outcome; reported in pain.014 (Phase 7). */
    void setReason(String instrId, StatusInfo status) {
        jdbc.sql("UPDATE rtp SET status_reason_code = :code, status_reason_text = :text WHERE instr_id = :id")
                .param("code", status.reasonCode())
                .param("text", Text.clip(status.reasonText(), 105))
                .param("id", instrId)
                .update();
    }

    void insertItems(String msgId, List<Item> items) {
        if (items.isEmpty()) {
            return;
        }
        SqlParameterSource[] params = items.stream()
                .map(i -> new MapSqlParameterSource()
                        .addValue("msg", msgId)
                        .addValue("instr", i.instrId())
                        .addValue("level", i.level().name())
                        .addValue("pmtInf", i.orgnlPmtInfId())
                        .addValue("orgnlInstr", i.orgnlInstrId())
                        .addValue("e2e", i.orgnlEndToEndId())
                        .addValue("stsId", i.stsId())
                        .addValue("code", i.status().code())
                        .addValue("reason", i.status().reasonCode())
                        .addValue("text", i.status().reasonText())
                        .addValue("result", i.result().name()))
                .toArray(SqlParameterSource[]::new);
        named.batchUpdate("""
                INSERT INTO payment_outcome (pain002_msg_id, instr_id, status_level, orgnl_pmt_inf_id, orgnl_instr_id,
                                             orgnl_end_to_end_id, sts_id, status_code, reason_code, reason_text, result)
                VALUES (:msg, :instr, :level, :pmtInf, :orgnlInstr, :e2e, :stsId, :code, :reason, :text, :result)""",
                params);
    }
}
