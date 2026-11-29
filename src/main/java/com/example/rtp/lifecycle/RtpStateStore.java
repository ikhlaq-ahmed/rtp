package com.example.rtp.lifecycle;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Reads and writes the status columns of {@code rtp} and appends to {@code status_history}. */
@Repository
class RtpStateStore {

    /**
     * @param executionDate the decided execution date, else the requested one; null if neither is known
     * @param deadline      the SLA deadline of the current status, null if it has none
     */
    record Versioned(String instrId, RtpState state, int version, LocalDate executionDate, Instant deadline) {
    }

    private final JdbcClient jdbc;
    private final NamedParameterJdbcTemplate named;

    RtpStateStore(JdbcClient jdbc, NamedParameterJdbcTemplate named) {
        this.jdbc = jdbc;
        this.named = named;
    }

    private static final String SELECT_STATE = """
            SELECT instr_id, current_status, timed_out_from, version, COALESCE(exctn_dt, reqd_exctn_dt) AS exec_date,
                   status_deadline
            FROM rtp""";
    /** Ids per IN list: well under SQL Server's 2,100 parameters per statement. */
    private static final int IN_CHUNK = 1000;

    Optional<Versioned> load(String instrId) {
        return jdbc.sql(SELECT_STATE + " WHERE instr_id = :id").param("id", instrId).query(RtpStateStore::map).optional();
    }

    /** The state of many RTPs in a few statements; ids not found are absent from the map. */
    Map<String, Versioned> loadAll(Collection<String> instrIds) {
        Map<String, Versioned> out = new HashMap<>();
        List<String> ids = new ArrayList<>(instrIds);
        for (int i = 0; i < ids.size(); i += IN_CHUNK) {
            jdbc.sql(SELECT_STATE + " WHERE instr_id IN (:ids)").param("ids", ids.subList(i, Math.min(ids.size(), i + IN_CHUNK)))
                    .query(RtpStateStore::map).list().forEach(v -> out.put(v.instrId(), v));
        }
        return out;
    }

    private static Versioned map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        String origin = rs.getString("timed_out_from");
        RtpState state = new RtpState(RtpStatus.valueOf(rs.getString("current_status")),
                origin == null ? null : RtpStatus.valueOf(origin));
        Date execDate = rs.getDate("exec_date");
        Timestamp deadline = rs.getTimestamp("status_deadline");
        return new Versioned(rs.getString("instr_id"), state, rs.getInt("version"),
                execDate == null ? null : execDate.toLocalDate(),
                deadline == null ? null : deadline.toLocalDateTime().toInstant(ZoneOffset.UTC));
    }

    /**
     * Optimistic write: succeeds only if nobody changed the row since {@code current} was read. Flags the RTP
     * for the delta reporter (ADR-0001).
     */
    private static final String CAS = """
            UPDATE rtp
            SET current_status = :status, timed_out_from = :origin, status_deadline = :deadline,
                report_due = 1,
                updated_at = :at, version = version + 1
            WHERE instr_id = :id AND version = :version""";

    /** CAS plus the optional details of a bulk change; a null detail leaves the column as it is. */
    private static final String CAS_WITH_DETAILS = """
            UPDATE rtp
            SET current_status = :status, timed_out_from = :origin, status_deadline = :deadline,
                report_due = 1,
                updated_at = :at, version = version + 1,
                exctn_dt = COALESCE(:exctnDt, exctn_dt),
                status_reason_code = COALESCE(:reasonCode, status_reason_code),
                status_reason_text = COALESCE(:reasonText, status_reason_text)
            WHERE instr_id = :id AND version = :version""";

    boolean compareAndSet(Versioned current, RtpState next, Instant deadline, Instant at) {
        return named.update(CAS, casParams(new Write(current, next, deadline, null, null, null), at)) == 1;
    }

    /** One planned optimistic write: from {@code current} to {@code next}, with the new status's deadline. */
    record Write(Versioned current, RtpState next, Instant deadline, LocalDate executionDate, String reasonCode,
                 String reasonText) {
    }

    /**
     * {@link #compareAndSet} for many RTPs in one JDBC batch. Returns the ids whose row had moved on (their version
     * no longer matched). Drivers that report no per-row counts are checked by reading the versions back.
     */
    List<String> compareAndSetAll(List<Write> writes, Instant at) {
        if (writes.isEmpty()) {
            return List.of();
        }
        int[] counts = named.batchUpdate(CAS_WITH_DETAILS, writes.stream().map(w -> casParams(w, at)).toArray(SqlParameterSource[]::new));
        List<String> lost = new ArrayList<>();
        boolean unknown = false;
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] == java.sql.Statement.SUCCESS_NO_INFO) {
                unknown = true;
            } else if (counts[i] != 1) {
                lost.add(writes.get(i).current().instrId());
            }
        }
        if (unknown) {
            Map<String, Versioned> now = loadAll(writes.stream().map(w -> w.current().instrId()).toList());
            lost.clear();
            for (Write w : writes) {
                Versioned v = now.get(w.current().instrId());
                if (v == null || v.version() != w.current().version() + 1 || !v.state().equals(w.next())) {
                    lost.add(w.current().instrId());
                }
            }
        }
        return lost;
    }

    private static MapSqlParameterSource casParams(Write w, Instant at) {
        return new MapSqlParameterSource()
                .addValue("status", w.next().status().name())
                .addValue("origin", w.next().timedOutFrom() == null ? null : w.next().timedOutFrom().name())
                .addValue("deadline", w.deadline() == null ? null : utc(w.deadline()))
                .addValue("at", utc(at))
                .addValue("id", w.current().instrId())
                .addValue("version", w.current().version())
                .addValue("exctnDt", w.executionDate(), java.sql.Types.DATE)
                .addValue("reasonCode", w.reasonCode(), java.sql.Types.VARCHAR)
                .addValue("reasonText", w.reasonText(), java.sql.Types.VARCHAR);
    }

    record HistoryRow(String instrId, RtpStatus from, RtpStatus to, String sourceMsgId) {
    }

    void appendHistoryAll(List<HistoryRow> rows, Instant at) {
        if (rows.isEmpty()) {
            return;
        }
        LocalDateTime when = utc(at);
        named.batchUpdate("""
                INSERT INTO status_history (instr_id, from_status, to_status, source_msg_id, changed_at)
                VALUES (:id, :from, :to, :src, :at)""", rows.stream().map(r -> new MapSqlParameterSource()
                        .addValue("id", r.instrId())
                        .addValue("from", r.from() == null ? null : r.from().name())
                        .addValue("to", r.to().name())
                        .addValue("src", r.sourceMsgId())
                        .addValue("at", when))
                .toArray(SqlParameterSource[]::new));
    }

    void appendHistory(String instrId, RtpStatus from, RtpStatus to, String sourceMsgId, Instant at) {
        jdbc.sql("""
                        INSERT INTO status_history (instr_id, from_status, to_status, source_msg_id, changed_at)
                        VALUES (:id, :from, :to, :src, :at)""")
                .param("id", instrId)
                .param("from", from == null ? null : from.name())
                .param("to", to.name())
                .param("src", sourceMsgId)
                .param("at", utc(at))
                .update();
    }

    void appendCreatedHistory(List<StatusChanger.Created> created, Instant at) {
        if (created.isEmpty()) {
            return;
        }
        LocalDateTime when = utc(at);
        SqlParameterSource[] params = created.stream()
                .map(c -> new MapSqlParameterSource()
                        .addValue("id", c.instrId())
                        .addValue("src", c.sourceMsgId())
                        .addValue("at", when))
                .toArray(SqlParameterSource[]::new);
        named.batchUpdate("""
                INSERT INTO status_history (instr_id, from_status, to_status, source_msg_id, changed_at)
                VALUES (:id, NULL, 'RECEIVED', :src, :at)""", params);
    }

    private static LocalDateTime utc(Instant at) {
        return LocalDateTime.ofInstant(at, ZoneOffset.UTC);
    }
}
