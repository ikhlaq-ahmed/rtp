package com.example.rtp.outcome;

import com.example.rtp.infra.DeadLetters;
import com.example.rtp.outcome.Pain002Receipt.Disposition;
import com.example.rtp.shared.Trace;
import jakarta.jms.BytesMessage;
import jakarta.jms.JMSException;
import jakarta.jms.Message;
import jakarta.jms.TextMessage;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jms.annotation.JmsListener;
import org.springframework.stereotype.Component;

/**
 * Consumes pain.002 from the Payment App on a transacted session (Spring Boot's default container factory).
 * Plan rule 10:
 * <ul>
 *   <li>a transient failure rolls back and the broker redelivers; after {@code rtp.outcome.max-deliveries}
 *       attempts the message moves to the L1 dead-letter queue, intact, for replay;</li>
 *   <li>a terminal one (not a pain.002, cannot be applied) is consumed by {@link OutcomeService}, which opens
 *       the exception case, and a copy moves to the L2 dead-letter queue.</li>
 * </ul>
 * Set the broker's own backout threshold (IBM MQ BOTHRESH) above max-deliveries, or leave it unset.
 */
@Component
@ConditionalOnProperty(name = "rtp.outcome.listener-enabled", matchIfMissing = true)
class Pain002Listener {

    private static final Logger log = LoggerFactory.getLogger(Pain002Listener.class);

    private final OutcomeService outcomes;
    private final DeadLetters deadLetters;
    private final int maxDeliveries;
    private final String l1;
    private final String l2;

    Pain002Listener(OutcomeService outcomes, DeadLetters deadLetters,
                    @Value("${rtp.outcome.max-deliveries:5}") int maxDeliveries,
                    @Value("${rtp.outcome.dlq-l1:RTP.PAIN002.DLQ.L1}") String l1,
                    @Value("${rtp.outcome.dlq-l2:RTP.PAIN002.DLQ.L2}") String l2) {
        this.outcomes = outcomes;
        this.deadLetters = deadLetters;
        this.maxDeliveries = maxDeliveries;
        this.l1 = l1;
        this.l2 = l2;
    }

    @JmsListener(id = "pain002Listener", destination = "${rtp.outcome.queue:RTP.PAIN002.IN}")
    void onMessage(Message message) throws JMSException {
        try (var ignored = Trace.continueOrStart(message.getStringProperty(Trace.HEADER))) {
            String body = body(message);
            if (body == null) {
                String reason = "Unsupported JMS message type " + message.getClass().getName();
                outcomes.receiveUnreadable(reason + ", JMSMessageID " + message.getJMSMessageID());
                toL2(message, "", reason);
                return;
            }
            Pain002Receipt receipt;
            try {
                receipt = outcomes.receive(body);
            } catch (RuntimeException e) {
                int deliveries = DeadLetters.deliveryCount(message);
                if (deliveries >= maxDeliveries) {
                    deadLetters.forward(DeadLetters.Level.L1, l1, message, body,
                            "Failed " + deliveries + " deliveries, last error: " + e);
                    return;
                }
                throw e; // roll back; the broker redelivers
            }
            if (receipt.disposition() == Disposition.INVALID || receipt.disposition() == Disposition.FAILED) {
                toL2(message, body, "pain.002 " + receipt.msgId() + " " + receipt.disposition() + "; see its exception case");
            }
        }
    }

    /**
     * The exception case is already committed when this runs, so a failed copy must not roll the message back:
     * redelivery would open the same case again on every attempt. Log it and consume the message.
     */
    private void toL2(Message message, String body, String reason) {
        try {
            deadLetters.forward(DeadLetters.Level.L2, l2, message, body, reason);
        } catch (JMSException | RuntimeException e) {
            log.error("Could not copy terminal message {} to {} ({}); consumed anyway, its exception case says why. Body: {}",
                    messageId(message), l2, e.getMessage(), body.length() > 2000 ? body.substring(0, 2000) + "..." : body, e);
        }
    }

    private static String messageId(Message message) {
        try {
            return message.getJMSMessageID();
        } catch (JMSException e) {
            return "?";
        }
    }

    private static String body(Message message) throws JMSException {
        if (message instanceof TextMessage text) {
            return text.getText();
        }
        if (message instanceof BytesMessage bytes) {
            byte[] b = new byte[(int) bytes.getBodyLength()];
            bytes.readBytes(b);
            return new String(b, StandardCharsets.UTF_8);
        }
        return null;
    }
}
