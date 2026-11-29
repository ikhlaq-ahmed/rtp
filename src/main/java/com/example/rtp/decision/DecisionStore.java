package com.example.rtp.decision;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Finds RTPs waiting for a Decision and records the Decision's details next to the status change. */
@Repository
class DecisionStore {

    private static final String SELECT = """
            SELECT r.instr_id, d.msg_id, r.debtor_iban, r.creditor_iban, r.creditor_agent_bic, r.end_to_end_id,
                   r.amount, r.reqd_exctn_dt, r.xpry_dt_tm
            FROM rtp r
            JOIN inbound_document d ON d.id = r.inbound_document_id
            JOIN inbound_file f ON f.id = d.inbound_file_id
            WHERE r.current_status = 'RECEIVED' AND f.status = 'ACCEPTED'
            """;
    private static final String PAGE = " ORDER BY d.inbound_file_id, d.ordinal, r.doc_seq OFFSET 0 ROWS FETCH NEXT :limit ROWS ONLY";

    private final JdbcClient jdbc;

    DecisionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** RTPs of one fully loaded file still waiting for a Decision, in file order. */
    List<DecisionInput> pendingInFile(long fileId, int limit) {
        return jdbc.sql(SELECT + " AND f.id = :file" + PAGE)
                .param("file", fileId).param("limit", limit)
                .query(DecisionStore::map).list();
    }

    /** RTPs of any fully loaded file that have waited since before {@code createdBefore} (UTC). */
    List<DecisionInput> pendingSince(LocalDateTime createdBefore, int limit) {
        return jdbc.sql(SELECT + " AND r.created_at <= :before" + PAGE)
                .param("before", createdBefore).param("limit", limit)
                .query(DecisionStore::map).list();
    }

    private static DecisionInput map(ResultSet rs, int row) throws SQLException {
        java.sql.Date reqd = rs.getDate("reqd_exctn_dt");
        Timestamp xpry = rs.getTimestamp("xpry_dt_tm");
        return new DecisionInput(
                rs.getString("instr_id"),
                rs.getString("msg_id"),
                rs.getString("debtor_iban"),
                rs.getString("creditor_iban"),
                rs.getString("creditor_agent_bic"),
                rs.getString("end_to_end_id"),
                rs.getBigDecimal("amount"),
                reqd == null ? null : reqd.toLocalDate(),
                xpry == null ? null : xpry.toLocalDateTime());
    }
}
