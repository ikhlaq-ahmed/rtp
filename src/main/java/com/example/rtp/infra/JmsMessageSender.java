package com.example.rtp.infra;

import jakarta.jms.TextMessage;
import java.util.Map;
import org.springframework.jms.core.JmsTemplate;

/** Sends a persistent TextMessage; headers become string properties. */
class JmsMessageSender implements MessageSender {

    private final JmsTemplate jms;

    JmsMessageSender(JmsTemplate jms) {
        this.jms = jms;
    }

    @Override
    public void send(String destination, String payload, Map<String, String> headers) {
        jms.send(destination, session -> {
            TextMessage message = session.createTextMessage(payload);
            for (Map.Entry<String, String> h : headers.entrySet()) {
                message.setStringProperty(h.getKey(), h.getValue());
            }
            return message;
        });
    }
}
