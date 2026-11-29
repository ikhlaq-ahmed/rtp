package com.example.rtp.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.testsupport.MutableClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Only published rows past retention leave the outbox; each is archived first, and still readable afterwards. */
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class OutboxHousekeepingTest {

    static final Instant NOW = Instant.parse("2026-11-29T02:30:00Z");

    @Autowired JdbcClient jdbc;
    @Autowired TransactionTemplate tx;

    MutableClock clock = new MutableClock(NOW);

    @BeforeEach
    void empty() {
        jdbc.sql("DELETE FROM outbox_archive").update();
        jdbc.sql("DELETE FROM outbox").update(); // inside the test transaction, rolled back afterwards
    }

    @Test
    void movesOnlyPublishedRowsOlderThanRetentionAndKeepsACopy() {
        long old1 = insert("PAIN001", "OLD-1", daysAgo(45), daysAgo(45), null);
        long old2 = insert("PAIN014", "OLD-2", daysAgo(31), daysAgo(31), null);
        long old3 = insert("PAIN014", "OLD-3", daysAgo(40), daysAgo(40), null);
        insert("PAIN001", "RECENT", daysAgo(10), daysAgo(10), null);            // sent, but within retention
        insert("PAIN001", "UNSENT", daysAgo(60), null, null);                   // still to publish
        insert("PAIN014", "FAILED", daysAgo(60), null, daysAgo(59));            // outbound dead letter (ADR-0012)

        int moved = housekeeping(true, 2).purge();                              // batch of 2: takes two rounds

        assertThat(moved).isEqualTo(3);
        assertThat(jdbc.sql("SELECT message_key FROM outbox ORDER BY message_key").query(String.class).list())
                .containsExactly("FAILED", "RECENT", "UNSENT");
        assertThat(jdbc.sql("SELECT id FROM outbox_archive ORDER BY id").query(Long.class).list())
                .containsExactly(old1, old2, old3);
        assertThat(jdbc.sql("SELECT payload FROM outbox_archive WHERE message_key = 'OLD-1'").query(String.class).single())
                .isEqualTo("<Document>OLD-1</Document>");
        assertThat(jdbc.sql("SELECT archived_at FROM outbox_archive WHERE message_key = 'OLD-2'").query(LocalDateTime.class).single())
                .isEqualTo(LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
        // The inspection API reads through outbox_all, so an archived message is still found, and still shows as sent.
        assertThat(jdbc.sql("SELECT COUNT(*) FROM outbox_all WHERE message_key IN ('OLD-1', 'RECENT') AND published_at IS NOT NULL")
                .query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void runningAgainFindsNothingAndDeletingWithoutArchiveLeavesNoCopy() {
        insert("PAIN001", "OLD", daysAgo(45), daysAgo(45), null);
        assertThat(housekeeping(false, 1000).purge()).isEqualTo(1);
        assertThat(housekeeping(false, 1000).purge()).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM outbox_archive").query(Integer.class).single()).isZero();
    }

    private OutboxHousekeeping housekeeping(boolean archive, int batch) {
        return new OutboxHousekeeping(jdbc, tx, clock, new SimpleMeterRegistry(), Duration.ofDays(30), archive, batch);
    }

    private static LocalDateTime daysAgo(int days) {
        return LocalDateTime.ofInstant(NOW, ZoneOffset.UTC).minusDays(days);
    }

    private long insert(String type, String key, LocalDateTime created, LocalDateTime published, LocalDateTime failed) {
        jdbc.sql("""
                        INSERT INTO outbox (destination, message_type, message_key, payload, created_at, published_at,
                                            attempts, next_attempt_at, failed_at)
                        VALUES ('Q', :type, :key, :payload, :created, :published, 1, :created, :failed)""")
                .param("type", type).param("key", key).param("payload", "<Document>" + key + "</Document>")
                .param("created", created).param("published", published).param("failed", failed).update();
        List<Long> id = jdbc.sql("SELECT id FROM outbox WHERE message_key = :key").param("key", key).query(Long.class).list();
        return id.getFirst();
    }
}
