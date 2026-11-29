package com.example.rtp.lifecycle;

import java.time.Duration;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code rtp.sla.*}
 *
 * @param rtpAccepted  an accepted RTP must be in a pain.001 within this
 * @param inPain001    a Payment must get a first pain.002 within this
 * @param businessZone for "end of the business day" after the execution date (PAYMENT_ACCEPTED_TECH)
 */
@ConfigurationProperties("rtp.sla")
public record SlaProperties(
        @DefaultValue("PT15M") Duration rtpAccepted,
        @DefaultValue("PT2H") Duration inPain001,
        @DefaultValue("Europe/Brussels") ZoneId businessZone) {
}
