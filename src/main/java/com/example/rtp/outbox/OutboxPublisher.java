package com.example.rtp.outbox;

import com.example.rtp.exception.ExceptionCaseType;
import com.example.rtp.exception.ExceptionCases;
import com.example.rtp.infra.MessageSender;
import com.example.rtp.shared.Trace;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends due outbox rows. Delivery is at-least-once: a crash between the send and marking the row
 * published sends it again, so the receiver must dedupe on the message's MsgId (the rtpMessageId header).
 * One publisher per JVM; several instances would need row claiming in the database.
 */
@Component
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private final OutboxStore store;
    private final MessageSender sender;
    private final ExceptionCases exceptionCases;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final OutboxProperties props;
    private final MeterRegistry meters;
    private final ReentrantLock lock = new ReentrantLock();

    OutboxPublisher(OutboxStore store, MessageSender sender, ExceptionCases exceptionCases, TransactionTemplate tx,
                    Clock clock, OutboxProperties props, MeterRegistry meters) {
        this.store = store;
        this.sender = sender;
        this.exceptionCases = exceptionCases;
        this.tx = tx;
        this.clock = clock;
        this.props = props;
        this.meters = meters;
    }

    @Scheduled(fixedDelayString = "${rtp.outbox.poll-interval:PT5S}")
    void scheduled() {
        try {
            publishDue();
        } catch (RuntimeException e) {
            log.error("Outbox publish cycle failed", e);
        }
    }

    /** Sends every row that is due now; returns how many were sent. */
    public int publishDue() {
        if (!lock.tryLock()) {
            return 0;
        }
        try {
            int sent = 0;
            for (OutboxStore.Pending row : store.due(utc(clock.instant()), props.batchSize())) {
                if (publish(row)) {
                    sent++;
                }
            }
            return sent;
        } finally {
            lock.unlock();
        }
    }

    private boolean publish(OutboxStore.Pending row) {
        Map<String, String> headers = OutboxHeaders.decode(row.headers());
        try (var ignored = MDC.putCloseable("msgId", row.messageKey());
             var trace = Trace.continueOrStart(headers.get(Trace.HEADER))) {
            try {
                sender.send(row.destination(), row.payload(), headers);
            } catch (RuntimeException e) {
                recordFailure(row, e);
                return false;
            }
            tx.executeWithoutResult(s -> store.markPublished(row.id(), utc(clock.instant())));
            meters.counter("rtp.outbox.published", "type", row.messageType()).increment();
            log.info("Published {} {} to {}", row.messageType(), row.messageKey(), row.destination());
            return true;
        }
    }

    private void recordFailure(OutboxStore.Pending row, RuntimeException e) {
        int attempts = row.attempts() + 1;
        Instant now = clock.instant();
        String error = e.getClass().getSimpleName() + ": " + e.getMessage();
        if (attempts >= props.maxAttempts()) {
            tx.executeWithoutResult(s -> {
                store.markFailed(row.id(), attempts, utc(now), error);
                exceptionCases.openForMessage(ExceptionCaseType.TERMINAL_ERROR, row.messageKey(),
                        "Gave up sending " + row.messageType() + " to " + row.destination() + " after " + attempts
                                + " attempts: " + error);
            });
            meters.counter("rtp.outbox.failed", "type", row.messageType()).increment();
            log.error("Gave up sending {} {} after {} attempts", row.messageType(), row.messageKey(), attempts, e);
        } else {
            Instant next = now.plus(backoff(attempts));
            tx.executeWithoutResult(s -> store.markRetry(row.id(), attempts, utc(next), error));
            log.warn("Sending {} {} failed (attempt {}), retry at {}: {}", row.messageType(), row.messageKey(), attempts, next, error);
        }
    }

    private Duration backoff(int attempts) {
        Duration d = props.baseBackoff().multipliedBy(1L << Math.min(attempts - 1, 30));
        return d.compareTo(props.maxBackoff()) > 0 ? props.maxBackoff() : d;
    }

    private static LocalDateTime utc(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
