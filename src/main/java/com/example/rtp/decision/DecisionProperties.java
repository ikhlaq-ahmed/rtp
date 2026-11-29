package com.example.rtp.decision;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code rtp.decision.*}
 *
 * @param auto             decide each file as soon as it is loaded
 * @param maxAmount        per-RTP limit (AM02 above it)
 * @param businessZone     time zone for "today" and the cut-off
 * @param sameDayCutOff    a past execution date is moved to today only before this time
 * @param blockedCreditors creditor IBANs or agent BICs to reject (MS03)
 * @param accountDirectory "stub" to use {@code stubAccounts}; leave unset when a real adapter is present
 * @param stubAccounts     IBAN to status, stub only
 * @param sweepAfter       the sweeper decides RTPs that have waited longer than this
 */
@ConfigurationProperties("rtp.decision")
record DecisionProperties(
        @DefaultValue("true") boolean auto,
        @DefaultValue("100000.00") BigDecimal maxAmount,
        @DefaultValue("Europe/Brussels") ZoneId businessZone,
        @DefaultValue("15:00") LocalTime sameDayCutOff,
        @DefaultValue Set<String> blockedCreditors,
        String accountDirectory,
        @DefaultValue Map<String, AccountStatus> stubAccounts,
        @DefaultValue("PT2M") Duration sweepAfter) {
}
