package com.example.rtp.ingest;

import com.example.rtp.shared.Text;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** SQL for inbound_file, file_fingerprint and inbound_document. Callers own the transactions. */
@Repository
class InboundFileStore {

    record Existing(long fileId, InboundFileStatus status) {
    }

    private final JdbcClient jdbc;

    InboundFileStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    long insertFile(String fileName, String sha256, LocalDateTime receivedAt) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("""
                        INSERT INTO inbound_file (file_name, sha256, received_at, status)
                        VALUES (:name, :sha, :at, 'RECEIVED')""")
                .param("name", Text.clip(fileName, 255))
                .param("sha", sha256)
                .param("at", receivedAt)
                .update(keys, "id");
        return keys.getKeyAs(Number.class).longValue();
    }

    Optional<Existing> fileByFingerprint(String sha256) {
        return jdbc.sql("""
                        SELECT f.id, f.status FROM file_fingerprint p JOIN inbound_file f ON f.id = p.inbound_file_id
                        WHERE p.sha256 = :sha""")
                .param("sha", sha256)
                .query((rs, i) -> new Existing(rs.getLong("id"), InboundFileStatus.valueOf(rs.getString("status"))))
                .optional();
    }

    void insertFingerprint(String sha256, long fileId) {
        jdbc.sql("INSERT INTO file_fingerprint (sha256, inbound_file_id) VALUES (:sha, :file)")
                .param("sha", sha256).param("file", fileId).update();
    }

    Optional<Long> fileHoldingDocument(String initgPtyKey, String msgId) {
        return jdbc.sql("SELECT inbound_file_id FROM inbound_document WHERE initg_pty_key = :key AND msg_id = :msg")
                .param("key", initgPtyKey).param("msg", msgId)
                .query(Long.class).optional();
    }

    long insertDocument(long fileId, DocumentSummary d, String groupReasonCode, String groupReasonText) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("""
                        INSERT INTO inbound_document (inbound_file_id, ordinal, msg_id, initg_pty_key, cre_dt_tm,
                                                      nb_of_txs, ctrl_sum, group_status, group_reason_code, group_reason_text)
                        VALUES (:file, :ordinal, :msg, :key, :creDtTm, :nb, :sum, :gs, :grc, :grt)""")
                .param("file", fileId)
                .param("ordinal", d.ordinal())
                .param("msg", Text.clip(d.msgId(), 35))
                .param("key", Text.clip(d.initgPtyKey(), 140))
                .param("creDtTm", creDtTm(d.creDtTm()))
                .param("nb", declaredCount(d))
                .param("sum", declaredOrCounted(d))
                .param("gs", groupReasonCode == null ? null : "RJCT")
                .param("grc", groupReasonCode)
                .param("grt", Text.clip(groupReasonText, 105))
                .update(keys, "id");
        return keys.getKeyAs(Number.class).longValue();
    }

    Map<Integer, IngestRuns.DocumentRef> documentsOf(long fileId) {
        Map<Integer, IngestRuns.DocumentRef> refs = new HashMap<>();
        jdbc.sql("SELECT id, ordinal, msg_id FROM inbound_document WHERE inbound_file_id = :file")
                .param("file", fileId)
                .query(rs -> {
                    refs.put(rs.getInt("ordinal"), new IngestRuns.DocumentRef(rs.getLong("id"), rs.getString("msg_id")));
                });
        return refs;
    }

    void setStatus(long fileId, InboundFileStatus status, String reason, Long duplicateOf) {
        jdbc.sql("""
                        UPDATE inbound_file SET status = :status, rejection_reason = :reason, duplicate_of_file_id = :dup
                        WHERE id = :id""")
                .param("status", status.name())
                .param("reason", Text.clip(reason, 1000))
                .param("dup", duplicateOf)
                .param("id", fileId)
                .update();
    }

    /** The GrpHdr values as the creditor declared them; counted values only when not declared or unparsable. */
    private static int declaredCount(DocumentSummary d) {
        try {
            return Integer.parseInt(d.declaredNbOfTxs().trim());
        } catch (RuntimeException e) {
            return d.countedTxs();
        }
    }

    private static BigDecimal declaredOrCounted(DocumentSummary d) {
        return d.declaredCtrlSum() != null ? d.declaredCtrlSum() : d.countedSum();
    }

    /** ISODateTime may carry an offset; store UTC. Without one, take it as given. */
    private static LocalDateTime creDtTm(String value) {
        try {
            return OffsetDateTime.parse(value).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
        } catch (DateTimeParseException | NullPointerException e) {
            try {
                return LocalDateTime.parse(value);
            } catch (DateTimeParseException | NullPointerException e2) {
                return LocalDateTime.of(1970, 1, 1, 0, 0);
            }
        }
    }

    /** The file's status, or empty if there is no such file. */
    Optional<InboundFileStatus> status(long fileId) {
        return jdbc.sql("SELECT status FROM inbound_file WHERE id = :id").param("id", fileId)
                .query(String.class).optional().map(InboundFileStatus::valueOf);
    }

    boolean isPaused(long fileId) {
        return jdbc.sql("SELECT COUNT(*) FROM inbound_file WHERE id = :id AND paused_at IS NOT NULL").param("id", fileId)
                .query(Integer.class).single() > 0;
    }

    /** Sets or (with null) clears the pause. */
    void setPaused(long fileId, LocalDateTime at) {
        jdbc.sql("UPDATE inbound_file SET paused_at = :at WHERE id = :id").param("at", at).param("id", fileId).update();
    }
}
