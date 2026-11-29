package com.example.rtp.outbox;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code rtp.outbox.*}: retry n waits min(baseBackoff * 2^(n-1), maxBackoff); after maxAttempts the
 * message is marked failed and an exception case is opened.
 */
@ConfigurationProperties("rtp.outbox")
record OutboxProperties(
        @DefaultValue("PT10S") Duration baseBackoff,
        @DefaultValue("PT10M") Duration maxBackoff,
        @DefaultValue("10") int maxAttempts,
        @DefaultValue("50") int batchSize) {
}
