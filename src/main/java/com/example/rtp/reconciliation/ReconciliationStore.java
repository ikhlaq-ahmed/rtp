package com.example.rtp.reconciliation;

import com.example.rtp.lifecycle.RtpStatus;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class ReconciliationStore {

    private final JdbcClient jdbc;

    ReconciliationStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<FileFacts> facts(long fileId) {
        record Header(String status, int declaredCount, BigDecimal declaredAmount, int missingCtrlSums) {
        }
        Optional<Header> header = jdbc.sql("""
                        SELECT f.status,
                               COALESCE(SUM(d.nb_of_txs), 0) AS declared_count,
                               SUM(d.ctrl_sum) AS declared_amount,
                               SUM(CASE WHEN d.id IS NOT NULL AND d.ctrl_sum IS NULL THEN 1 ELSE 0 END) AS missing
                        FROM inbound_file f LEFT JOIN inbound_document d ON d.inbound_file_id = f.id
                        WHERE f.id = :f
                        GROUP BY f.status""")
                .param("f", fileId)
                .query((rs, i) -> new Header(rs.getString("status"), rs.getInt("declared_count"),
                        money(rs.getBigDecimal("declared_amount")), rs.getInt("missing")))
                .optional();
        if (header.isEmpty()) {
            return Optional.empty();
        }
        Map<RtpStatus, Tally> byStatus = new EnumMap<>(RtpStatus.class);
        jdbc.sql("""
                        SELECT r.current_status, COUNT(*) AS n, COALESCE(SUM(r.amount), 0) AS amount,
                               SUM(CASE WHEN r.amount IS NULL THEN 1 ELSE 0 END) AS unknown_amounts
                        FROM rtp r JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE d.inbound_file_id = :f
                        GROUP BY r.current_status""")
                .param("f", fileId)
                .query((rs, i) -> byStatus.put(RtpStatus.valueOf(rs.getString("current_status")),
                        new Tally(rs.getInt("n"), money(rs.getBigDecimal("amount")), rs.getInt("unknown_amounts"))))
                .list();
        Header h = header.get();
        BigDecimal declaredAmount = h.missingCtrlSums() > 0 ? null : h.declaredAmount();
        return Optional.of(new FileFacts(fileId, h.status(), h.declaredCount(), declaredAmount, byStatus));
    }

    /** Accepted files whose last snapshot isn't complete (or that have none yet), oldest first. */
    List<Long> openFileIds(int limit) {
        return jdbc.sql("""
                        SELECT f.id FROM inbound_file f
                        LEFT JOIN file_reconciliation r ON r.inbound_file_id = f.id
                        WHERE f.status = 'ACCEPTED' AND (r.complete IS NULL OR r.complete = 0)
                        ORDER BY f.id OFFSET 0 ROWS FETCH NEXT :limit ROWS ONLY""")
                .param("limit", limit).query(Long.class).list();
    }

    List<Long> fileIdsOfPain001(String pain001MsgId) {
        return jdbc.sql("""
                        SELECT DISTINCT d.inbound_file_id FROM rtp r
                        JOIN inbound_document d ON d.id = r.inbound_document_id
                        WHERE r.pain001_msg_id = :m""")
                .param("m", pain001MsgId).query(Long.class).list();
    }

    void saveSnapshot(Reconciliation r, LocalDateTime at) {
        Map<Bucket, Tally> b = r.buckets();
        String set = """
                computed_at = :at, received = :received, declared_amount = :declared,
                validation_failed_count = :vfc, validation_failed_amount = :vfa,
                rtp_rejected_count = :rrc, rtp_rejected_amount = :rra,
                settled_count = :sc, settled_amount = :sa,
                payment_rejected_count = :prc, payment_rejected_amount = :pra,
                pending_count = :pc, pending_amount = :pa,
                count_check = :cc, amount_check = :ac, complete = :complete""";
        var update = bind(jdbc.sql("UPDATE file_reconciliation SET " + set + " WHERE inbound_file_id = :f"), r, b, at);
        if (update.update() == 0) {
            bind(jdbc.sql("""
                    INSERT INTO file_reconciliation (inbound_file_id, computed_at, received, declared_amount,
                        validation_failed_count, validation_failed_amount, rtp_rejected_count, rtp_rejected_amount,
                        settled_count, settled_amount, payment_rejected_count, payment_rejected_amount,
                        pending_count, pending_amount, count_check, amount_check, complete)
                    VALUES (:f, :at, :received, :declared, :vfc, :vfa, :rrc, :rra, :sc, :sa, :prc, :pra, :pc, :pa,
                        :cc, :ac, :complete)"""), r, b, at).update();
        }
    }

    private static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec spec, Reconciliation r, Map<Bucket, Tally> b,
                                                 LocalDateTime at) {
        return spec.param("f", r.fileId()).param("at", at).param("received", r.received())
                .param("declared", r.declaredAmount())
                .param("vfc", t(b, Bucket.VALIDATION_FAILED).count()).param("vfa", t(b, Bucket.VALIDATION_FAILED).amount())
                .param("rrc", t(b, Bucket.RTP_REJECTED).count()).param("rra", t(b, Bucket.RTP_REJECTED).amount())
                .param("sc", t(b, Bucket.SETTLED).count()).param("sa", t(b, Bucket.SETTLED).amount())
                .param("prc", t(b, Bucket.PAYMENT_REJECTED).count()).param("pra", t(b, Bucket.PAYMENT_REJECTED).amount())
                .param("pc", t(b, Bucket.PENDING).count()).param("pa", t(b, Bucket.PENDING).amount())
                .param("cc", r.countCheck().name()).param("ac", r.amountCheck().name())
                .param("complete", r.complete() ? 1 : 0);
    }

    /** DECIMAL(18,5) to the shortest scale of at least 2, so 10.00000 reads as 10.00. */
    static BigDecimal money(BigDecimal amount) {
        if (amount == null) {
            return null;
        }
        BigDecimal stripped = amount.stripTrailingZeros();
        return stripped.scale() < 2 ? stripped.setScale(2) : stripped;
    }

    private static Tally t(Map<Bucket, Tally> buckets, Bucket bucket) {
        return buckets.getOrDefault(bucket, Tally.ZERO);
    }
}
