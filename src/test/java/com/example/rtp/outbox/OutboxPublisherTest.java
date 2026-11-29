package com.example.rtp.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.exception.ExceptionCases;
import com.example.rtp.infra.MessageSender;
import com.example.rtp.testsupport.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Publishing, retry with backoff, and giving up loudly. Uses a scripted sender instead of a broker. */
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class OutboxPublisherTest {

    static final Instant T0 = Instant.parse("2026-11-28T09:00:00Z");

    @Autowired JdbcClient jdbc;
    @Autowired TransactionTemplate tx;

    MutableClock clock;
    ScriptedSender sender;
    OutboxWriter writer;
    OutboxPublisher publisher;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(T0);
        sender = new ScriptedSender();
        OutboxStore store = new OutboxStore(jdbc);
        writer = new OutboxWriter(store, clock);
        OutboxProperties props = new OutboxProperties(Duration.ofSeconds(10), Duration.ofMinutes(10), 3, 50);
        publisher = new OutboxPublisher(store, sender, new ExceptionCases(jdbc, clock), tx, clock, props,
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            jdbc.sql("DELETE FROM outbox").update(); // inside the test transaction, rolled back afterwards
        }
    }

    @Test
    void publishesDueMessagesInOrderWithTheirHeaders() {
        writer.enqueue("Q.A", "PAIN001", "M-1", "<a/>", Map.of("rtpMessageType", "PAIN001", "rtpMessageId", "M-1"));
        writer.enqueue("Q.A", "PAIN001", "M-2", "<b/>", Map.of("rtpMessageId", "M-2"));

        int sent = publisher.publishDue();

        assertThat(sent).isEqualTo(2);
        assertThat(sender.sent).extracting(s -> s.destination() + ":" + s.payload()).containsExactly("Q.A:<a/>", "Q.A:<b/>");
        assertThat(sender.sent.getFirst().headers()).containsEntry("rtpMessageType", "PAIN001").containsEntry("rtpMessageId", "M-1");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM outbox WHERE published_at IS NULL").query(Integer.class).single()).isZero();
        assertThat(publisher.publishDue()).as("nothing is sent twice").isZero();
    }

    @Test
    void theTraceThatWroteAMessageTravelsWithIt() {
        String incoming = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        try (var ignored = com.example.rtp.shared.Trace.continueOrStart(incoming)) {
            writer.enqueue("Q.A", "PAIN001", "M-T", "<t/>", Map.of("rtpMessageId", "M-T"));
        }

        publisher.publishDue();

        assertThat(sender.sent.getFirst().headers().get("traceparent"))
                .startsWith("00-4bf92f3577b34da6a3ce929d0e0e4736-");
    }

    @Test
    void aFailedSendIsRetriedWithExponentialBackoff() {
        writer.enqueue("Q.A", "PAIN001", "M-1", "<a/>", Map.of());
        sender.failNext(2);

        publisher.publishDue();
        assertThat(row("M-1")).containsEntry("attempts", 1).containsEntry("next_attempt_at", utc(T0.plusSeconds(10)));
        assertThat((String) row("M-1").get("last_error")).contains("broker unavailable");

        assertThat(publisher.publishDue()).as("not due yet").isZero();

        clock.set(T0.plusSeconds(10));
        publisher.publishDue();
        assertThat(row("M-1")).containsEntry("attempts", 2).containsEntry("next_attempt_at", utc(T0.plusSeconds(30)));

        clock.set(T0.plusSeconds(30));
        assertThat(publisher.publishDue()).isEqualTo(1);
        assertThat(row("M-1").get("published_at")).isNotNull();
    }

    @Test
    void afterTheLastAttemptTheMessageIsMarkedFailedAndAnExceptionCaseIsOpened() {
        String key = "M-" + UUID.randomUUID().toString().substring(0, 8);
        writer.enqueue("Q.A", "PAIN001", key, "<a/>", Map.of());
        sender.failNext(3);

        for (int i = 0; i < 3; i++) {
            clock.set(T0.plus(Duration.ofHours(i)));
            publisher.publishDue();
        }

        assertThat(row(key).get("failed_at")).isNotNull();
        assertThat(row(key).get("published_at")).isNull();
        clock.set(T0.plus(Duration.ofDays(1)));
        assertThat(publisher.publishDue()).as("failed messages are not retried automatically").isZero();
        assertThat(jdbc.sql("SELECT case_type FROM exception_case WHERE source_msg_id = :k").param("k", key)
                .query(String.class).list()).containsExactly("TERMINAL_ERROR");
    }

    @Test
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void enqueueRequiresTheCallersTransaction() {
        // Rule 5: an outbox row must commit with the status change that caused it.
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> writer.enqueue("Q.A", "PAIN001", "M-X", "<a/>", Map.of()))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
    }

    private Map<String, Object> row(String key) {
        Map<String, Object> out = new java.util.HashMap<>();
        jdbc.sql("SELECT attempts, next_attempt_at, last_error, published_at, failed_at FROM outbox WHERE message_key = :k")
                .param("k", key).query().singleRow()
                .forEach((k, v) -> out.put(k.toLowerCase(), v instanceof java.sql.Timestamp ts ? ts.toLocalDateTime() : v));
        return out;
    }

    private static LocalDateTime utc(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    record Sent(String destination, String payload, Map<String, String> headers) {
    }

    static final class ScriptedSender implements MessageSender {
        final List<Sent> sent = new ArrayList<>();
        int failuresLeft;

        void failNext(int n) {
            failuresLeft = n;
        }

        @Override
        public void send(String destination, String payload, Map<String, String> headers) {
            if (failuresLeft > 0) {
                failuresLeft--;
                throw new IllegalStateException("broker unavailable");
            }
            sent.add(new Sent(destination, payload, headers));
        }
    }
}
