package com.example.rtp.exception;

import com.example.rtp.lifecycle.RtpRecoveredFromTimeout;
import com.example.rtp.shared.Text;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Exception cases: the "no silent drops" record for anything a human must look at. Opening and the automatic
 * closes run inside the caller's transaction, so a case exists exactly when the thing it describes committed.
 */
@Service
public class ExceptionCases {

    private static final Logger log = LoggerFactory.getLogger(ExceptionCases.class);
    private static final String COLUMNS =
            "id, case_type, instr_id, inbound_file_id, source_msg_id, opened_at, closed_at, detail, resolution";

    public enum Filter { OPEN, CLOSED, ALL }

    public enum CloseResult { CLOSED, NOT_FOUND, ALREADY_CLOSED }

    private final JdbcClient jdbc;
    private final Clock clock;

    public ExceptionCases(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** For a message that is not tied to one file or RTP, e.g. an outbound pain.001 the publisher gave up on. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void openForMessage(ExceptionCaseType type, String sourceMsgId, String detail) {
        insert(type, null, null, sourceMsgId, detail);
        log.warn("Exception case {} opened for message {}: {}", type, sourceMsgId, detail);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void openForRtp(ExceptionCaseType type, String instrId, String sourceMsgId, String detail) {
        insert(type, instrId, null, sourceMsgId, detail);
        log.warn("Exception case {} opened for RTP {}: {}", type, instrId, detail);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void openForFile(ExceptionCaseType type, long inboundFileId, String sourceMsgId, String detail) {
        insert(type, null, inboundFileId, sourceMsgId, detail);
        log.warn("Exception case {} opened for inbound file {}: {}", type, inboundFileId, detail);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean hasOpenForFile(ExceptionCaseType type, long inboundFileId) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM exception_case
                        WHERE case_type = :type AND inbound_file_id = :file AND closed_at IS NULL""")
                .param("type", type.name()).param("file", inboundFileId).query(Integer.class).single() > 0;
    }

    /** Closes every open case of this type for the file; returns how many. */
    @Transactional(propagation = Propagation.MANDATORY)
    public int closeOpenForFile(ExceptionCaseType type, long inboundFileId, String resolution) {
        int n = jdbc.sql("""
                        UPDATE exception_case SET closed_at = :at, resolution = :res
                        WHERE case_type = :type AND inbound_file_id = :file AND closed_at IS NULL""")
                .param("at", now()).param("res", Text.clip(resolution, 1000))
                .param("type", type.name()).param("file", inboundFileId).update();
        if (n > 0) {
            log.info("Closed {} {} case(s) for inbound file {}: {}", n, type, inboundFileId, resolution);
        }
        return n;
    }

    /** Closes every open case of this type for the RTP; returns how many. */
    @Transactional(propagation = Propagation.MANDATORY)
    public int closeOpenForRtp(ExceptionCaseType type, String instrId, String resolution) {
        int n = jdbc.sql("""
                        UPDATE exception_case SET closed_at = :at, resolution = :res
                        WHERE case_type = :type AND instr_id = :id AND closed_at IS NULL""")
                .param("at", now()).param("res", Text.clip(resolution, 1000))
                .param("type", type.name()).param("id", instrId).update();
        if (n > 0) {
            log.info("Closed {} {} case(s) for RTP {}: {}", n, type, instrId, resolution);
        }
        return n;
    }

    /** A timed-out RTP that moves on closes its TIMED_OUT case, in the same transaction (ADR-0002). */
    @EventListener
    public void onRecovered(RtpRecoveredFromTimeout event) {
        closeOpenForRtp(ExceptionCaseType.TIMED_OUT, event.instrId(), "Recovered: TIMED_OUT (from "
                + event.timedOutFrom() + ") -> " + event.to()
                + (event.sourceMsgId() == null ? "" : " by " + event.sourceMsgId()));
    }

    /** Closes one case by hand. */
    @Transactional
    public CloseResult close(long id, String resolution) {
        Optional<ExceptionCase> found = find(id);
        if (found.isEmpty()) {
            return CloseResult.NOT_FOUND;
        }
        int n = jdbc.sql("UPDATE exception_case SET closed_at = :at, resolution = :res WHERE id = :id AND closed_at IS NULL")
                .param("at", now()).param("res", Text.clip(resolution, 1000)).param("id", id).update();
        if (n == 0) {
            return CloseResult.ALREADY_CLOSED;
        }
        log.info("Exception case {} closed by hand: {}", id, resolution);
        return CloseResult.CLOSED;
    }

    @Transactional(readOnly = true)
    public Optional<ExceptionCase> find(long id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM exception_case WHERE id = :id").param("id", id)
                .query(ExceptionCases::map).optional();
    }

    /** Newest first. {@code type} null means every type. */
    @Transactional(readOnly = true)
    public List<ExceptionCase> list(ExceptionCaseType type, Filter filter, int limit) {
        String where = switch (filter) {
            case OPEN -> " WHERE closed_at IS NULL";
            case CLOSED -> " WHERE closed_at IS NOT NULL";
            case ALL -> " WHERE 1 = 1";
        };
        if (type != null) {
            where += " AND case_type = :type";
        }
        var spec = jdbc.sql("SELECT " + COLUMNS + " FROM exception_case" + where
                + " ORDER BY id DESC OFFSET 0 ROWS FETCH NEXT :limit ROWS ONLY").param("limit", limit);
        if (type != null) {
            spec = spec.param("type", type.name());
        }
        return spec.query(ExceptionCases::map).list();
    }

    private void insert(ExceptionCaseType type, String instrId, Long fileId, String sourceMsgId, String detail) {
        jdbc.sql("""
                        INSERT INTO exception_case (case_type, instr_id, inbound_file_id, source_msg_id, opened_at, detail)
                        VALUES (:type, :id, :file, :src, :at, :detail)""")
                .param("type", type.name())
                .param("id", instrId)
                .param("file", fileId)
                .param("src", Text.clip(sourceMsgId, 35))
                .param("at", now())
                .param("detail", Text.clip(detail, 4000))
                .update();
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static ExceptionCase map(ResultSet rs, int row) throws SQLException {
        long file = rs.getLong("inbound_file_id");
        Long fileId = rs.wasNull() ? null : file;
        return new ExceptionCase(rs.getLong("id"), ExceptionCaseType.valueOf(rs.getString("case_type")),
                rs.getString("instr_id"), fileId, rs.getString("source_msg_id"),
                instant(rs.getTimestamp("opened_at")), instant(rs.getTimestamp("closed_at")),
                rs.getString("detail"), rs.getString("resolution"));
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime().toInstant(ZoneOffset.UTC);
    }
}
