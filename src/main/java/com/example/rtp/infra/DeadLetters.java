package com.example.rtp.infra;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.jms.JMSException;
import jakarta.jms.Message;
import jakarta.jms.TextMessage;
import java.util.Collections;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.stereotype.Component;

/**
 * Moves an inbound message to a dead-letter queue (plan rule 10). L1: retries exhausted on a transient error;
 * the message is intact and can be replayed once the cause is fixed. L2: terminal, retrying can never succeed;
 * the caller has already opened an exception case.
 *
 * <p>Called from a JMS listener with a transacted session: the send joins that session's local transaction,
 * so the forward and the consume of the original commit together.
 */
@Component
public class DeadLetters {

    private static final Logger log = LoggerFactory.getLogger(DeadLetters.class);

    public enum Level { L1, L2 }

    public static final String REASON = "rtpDeadLetterReason";
    public static final String LEVEL = "rtpDeadLetterLevel";
    public static final String ORIGINAL_ID = "rtpOriginalJmsMessageId";
    public static final String DELIVERY_COUNT = "rtpDeliveryCount";

    private final JmsTemplate jms;
    private final MeterRegistry meters;

    DeadLetters(JmsTemplate jms, MeterRegistry meters) {
        this.jms = jms;
        this.meters = meters;
    }

    public void forward(Level level, String queue, Message original, String body, String reason) throws JMSException {
        String originalId = original.getJMSMessageID();
        int deliveries = deliveryCount(original);
        jms.send(queue, session -> {
            TextMessage copy = session.createTextMessage(body);
            for (Object name : Collections.list(original.getPropertyNames())) {
                String key = (String) name;
                if (copyable(key)) {
                    copy.setObjectProperty(key, original.getObjectProperty(key));
                }
            }
            copy.setStringProperty(LEVEL, level.name());
            copy.setStringProperty(REASON, reason.length() > 1000 ? reason.substring(0, 1000) : reason);
            copy.setStringProperty(ORIGINAL_ID, originalId);
            copy.setIntProperty(DELIVERY_COUNT, deliveries);
            return copy;
        });
        meters.counter("rtp.dlq.forwarded", "level", level.name(), "queue", queue).increment();
        log.error("Message {} moved to {} dead-letter queue {} after {} deliveries: {}", originalId, level, queue,
                deliveries, reason);
    }

    /**
     * Whether a property of the original can be set on the copy. Messages from non-JMS clients (STOMP, AMQP) can
     * carry property names such as {@code destination-type} that the JMS API refuses to set; JMS-reserved names
     * are the broker's to set.
     */
    static boolean copyable(String name) {
        if (name == null || name.isEmpty() || name.startsWith("JMS") || !Character.isJavaIdentifierStart(name.charAt(0))) {
            return false;
        }
        return name.chars().skip(1).allMatch(Character::isJavaIdentifierPart);
    }

    /** JMSXDeliveryCount, 1 on the first delivery; brokers that don't set it count as a first delivery. */
    public static int deliveryCount(Message message) throws JMSException {
        return message.propertyExists("JMSXDeliveryCount") ? Math.max(1, message.getIntProperty("JMSXDeliveryCount")) : 1;
    }
}
