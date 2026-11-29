package com.example.rtp.infra;

import java.util.Map;

/**
 * Port for putting one message on a queue. Only the outbox publisher calls it. The JMS adapter is the
 * default; the company framework's MQ adapter can replace it without touching the domain.
 * Header names must be valid JMS property names (Java identifiers).
 */
public interface MessageSender {

    void send(String destination, String payload, Map<String, String> headers);
}
