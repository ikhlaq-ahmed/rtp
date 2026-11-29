package com.example.rtp.outbox;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Queues an outbound message in the caller's transaction (plan rule 5). The message only exists if the
 * status change that caused it commits; the publisher sends it afterwards.
 */
@Component
public class OutboxWriter {

    private final OutboxStore store;
    private final Clock clock;

    OutboxWriter(OutboxStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    /**
     * @param messageType e.g. PAIN001, PAIN014; with {@code messageKey} (the message's MsgId) it is unique
     */
    public void enqueue(String destination, String messageType, String messageKey, String payload, Map<String, String> headers) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalTransactionStateException(
                    "OutboxWriter.enqueue must run inside the transaction that changes the status it reports");
        }
        Map<String, String> withTrace = new java.util.LinkedHashMap<>(headers);
        String traceparent = com.example.rtp.shared.Trace.currentTraceparent();
        if (traceparent != null) {
            withTrace.putIfAbsent(com.example.rtp.shared.Trace.HEADER, traceparent); // followed into MQ (plan rule 11)
        }
        store.insert(destination, messageType, messageKey, payload, OutboxHeaders.encode(withTrace),
                LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
    }
}
