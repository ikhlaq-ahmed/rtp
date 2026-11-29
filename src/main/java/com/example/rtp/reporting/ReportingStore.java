package com.example.rtp.reporting;

import com.example.rtp.lifecycle.RtpStatus;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class ReportingStore {

    /** An RTP flagged report_due, as read by the reporter. */
    record DueRtp(String instrId, String orgnlPmtInfId, String orgnlInstrId, String endToEndId, RtpStatus current,
                  RtpStatus lastReported, int version, String reasonCode, String reasonText) {
    }

    /** One reported item, as stored in status_report_item. */
    record ReportedItem(String stsId, String instrId, RtpStatus reported, String code, String reasonCode,
                        String reasonText) {
    }

    private final JdbcClient jdbc;
    private final NamedParameterJdbcTemplate named;

    ReportingStore(JdbcClient jdbc, NamedParameterJdbcTemplate named) {
        this.jdbc = jdbc;
        this.named = named;
    }

    /** Documents of accepted files with at least one RTP flagged report_due, oldest first. */
    List<Long> documentsDue(int limit) {
        return jdbc.sql("""
                        SELECT d.id FROM inbound_document d JOIN inbound_file f ON f.id = d.inbound_file_id
                        WHERE f.status = 'ACCEPTED'
                          AND EXISTS (SELECT 1 FROM rtp r WHERE r.inbound_document_id = d.id AND r.report_due = 1)
                        ORDER BY d.id OFFSET 0 ROWS FETCH NEXT :limit ROWS ONLY""")
                .param("limit", limit).query(Long.class).list();
    }

    /** Documents rejected as a whole (control totals) whose group-level report hasn't been written yet. */
    List<Long> groupRejectionsDue(int limit) {
        return jdbc.sql("""
                        SELECT d.id FROM inbound_document d JOIN inbound_file f ON f.id = d.inbound_file_id
                        WHERE f.status = 'REJECTED_CONTROL_TOTALS' AND d.group_status = 'RJCT'
                          AND NOT EXISTS (SELECT 1 FROM outbound_pain014 p
                                          WHERE p.inbound_document_id = d.id AND p.group_status = 'RJCT')
                        ORDER BY d.id OFFSET 0 ROWS FETCH NEXT :limit ROWS ONLY""")
                .param("limit", limit).query(Long.class).list();
    }

    Optional<StatusReport.OriginalDocument> document(long id) {
        return jdbc.sql("SELECT id, msg_id, cre_dt_tm, nb_of_txs, ctrl_sum FROM inbound_document WHERE id = :id")
                .param("id", id)
                .query((rs, i) -> new StatusReport.OriginalDocument(rs.getLong("id"), rs.getString("msg_id"),
                        rs.getTimestamp("cre_dt_tm").toLocalDateTime(), rs.getInt("nb_of_txs"),
                        rs.getBigDecimal("ctrl_sum")))
                .optional();
    }

    Optional<StatusReport.GroupStatus> groupStatus(long documentId) {
        return jdbc.sql("""
                        SELECT group_status, group_reason_code, group_reason_text FROM inbound_document
                        WHERE id = :id AND group_status IS NOT NULL""")
                .param("id", documentId)
                .query((rs, i) -> new StatusReport.GroupStatus(rs.getString(1), rs.getString(2), rs.getString(3)))
                .optional();
    }

    List<DueRtp> dueRtps(long documentId, int limit) {
        return jdbc.sql("""
                        SELECT instr_id, orgnl_pmt_inf_id, orgnl_instr_id, end_to_end_id, current_status,
                               last_reported_status, version, status_reason_code, status_reason_text
                        FROM rtp WHERE inbound_document_id = :doc AND report_due = 1
                        ORDER BY doc_seq OFFSET 0 ROWS FETCH NEXT :limit ROWS ONLY""")
                .param("doc", documentId).param("limit", limit)
                .query((rs, i) -> {
                    String last = rs.getString("last_reported_status");
                    return new DueRtp(rs.getString("instr_id"), rs.getString("orgnl_pmt_inf_id"),
                            rs.getString("orgnl_instr_id"), rs.getString("end_to_end_id"),
                            RtpStatus.valueOf(rs.getString("current_status")),
                            last == null ? null : RtpStatus.valueOf(last), rs.getInt("version"),
                            rs.getString("status_reason_code"), rs.getString("status_reason_text"));
                })
                .list();
    }

    /**
     * Advances last_reported_status from {@code previous} to {@code reported}. Clears report_due only if the RTP
     * hasn't changed since it was read; otherwise the newer change stays due. Returns false if someone else
     * reported it in the meantime (the previous value no longer matches).
     */
    boolean markReported(DueRtp rtp, RtpStatus reported) {
        return jdbc.sql("""
                        UPDATE rtp SET last_reported_status = :reported,
                                       report_due = CASE WHEN version = :version THEN 0 ELSE 1 END
                        WHERE instr_id = :id AND COALESCE(last_reported_status, '-') = :previous""")
                .param("reported", reported == null ? null : reported.name())
                .param("version", rtp.version())
                .param("id", rtp.instrId())
                .param("previous", rtp.lastReported() == null ? "-" : rtp.lastReported().name())
                .update() == 1;
    }

    void insertReport(String msgId, long documentId, String groupStatus, int items, LocalDateTime at) {
        jdbc.sql("""
                        INSERT INTO outbound_pain014 (msg_id, inbound_document_id, created_at, group_status, nb_of_items)
                        VALUES (:msg, :doc, :at, :gs, :n)""")
                .param("msg", msgId).param("doc", documentId).param("at", at).param("gs", groupStatus)
                .param("n", items).update();
    }

    void insertItems(String msgId, List<ReportedItem> items) {
        if (items.isEmpty()) {
            return;
        }
        SqlParameterSource[] params = items.stream()
                .map(i -> new MapSqlParameterSource()
                        .addValue("sts", i.stsId())
                        .addValue("msg", msgId)
                        .addValue("instr", i.instrId())
                        .addValue("status", i.reported().name())
                        .addValue("code", i.code())
                        .addValue("reason", i.reasonCode())
                        .addValue("text", i.reasonText()))
                .toArray(SqlParameterSource[]::new);
        named.batchUpdate("""
                INSERT INTO status_report_item (sts_id, pain014_msg_id, instr_id, reported_status, reported_code,
                                                reason_code, reason_text)
                VALUES (:sts, :msg, :instr, :status, :code, :reason, :text)""", params);
    }
}
