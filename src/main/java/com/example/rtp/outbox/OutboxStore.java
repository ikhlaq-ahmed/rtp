package com.example.rtp.outbox;

import com.example.rtp.shared.Text;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class OutboxStore {

    record Pending(long id, String destination, String messageType, String messageKey, String payload,
                   String headers, int attempts) {
    }

    private final JdbcClient jdbc;

    OutboxStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void insert(String destination, String type, String key, String payload, String headers, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO outbox (destination, message_type, message_key, payload, headers, created_at, next_attempt_at)
                        VALUES (:dest, :type, :key, :payload, :headers, :now, :now)""")
                .param("dest", destination).param("type", type).param("key", key)
                .param("payload", payload).param("headers", headers).param("now", now)
                .update();
    }

    List<Pending> due(LocalDateTime now, int limit) {
        return jdbc.sql("""
                        SELECT id, destination, message_type, message_key, payload, headers, attempts FROM outbox
                        WHERE published_at IS NULL AND failed_at IS NULL AND next_attempt_at <= :now
                        ORDER BY id OFFSET 0 ROWS FETCH NEXT :limit ROWS ONLY""")
                .param("now", now).param("limit", limit)
                .query((rs, i) -> new Pending(rs.getLong("id"), rs.getString("destination"), rs.getString("message_type"),
                        rs.getString("message_key"), rs.getString("payload"), rs.getString("headers"), rs.getInt("attempts")))
                .list();
    }

    void markPublished(long id, LocalDateTime now) {
        jdbc.sql("UPDATE outbox SET published_at = :now, attempts = attempts + 1, last_error = NULL WHERE id = :id")
                .param("now", now).param("id", id).update();
    }

    void markRetry(long id, int attempts, LocalDateTime next, String error) {
        jdbc.sql("UPDATE outbox SET attempts = :a, next_attempt_at = :next, last_error = :err WHERE id = :id")
                .param("a", attempts).param("next", next).param("err", Text.clip(error, 2000)).param("id", id).update();
    }

    void markFailed(long id, int attempts, LocalDateTime now, String error) {
        jdbc.sql("UPDATE outbox SET attempts = :a, failed_at = :now, last_error = :err WHERE id = :id")
                .param("a", attempts).param("now", now).param("err", Text.clip(error, 2000)).param("id", id).update();
    }
}
