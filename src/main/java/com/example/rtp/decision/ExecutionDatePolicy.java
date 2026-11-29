package com.example.rtp.decision;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;

/**
 * Which date we execute on. A future date or today is kept. A past date moves to today while we are
 * still before the same-day cut-off; after it there is no valid date (reject DT01).
 * "Today" and the cut-off are in the business time zone, not UTC.
 */
public class ExecutionDatePolicy {

    private final Clock clock;
    private final ZoneId zone;
    private final LocalTime cutOff;

    public ExecutionDatePolicy(Clock clock, ZoneId zone, LocalTime cutOff) {
        this.clock = clock;
        this.zone = zone;
        this.cutOff = cutOff;
    }

    public Optional<LocalDate> effectiveDate(LocalDate requested) {
        if (requested == null) {
            return Optional.empty();
        }
        ZonedDateTime now = ZonedDateTime.ofInstant(clock.instant(), zone);
        LocalDate today = now.toLocalDate();
        if (!requested.isBefore(today)) {
            return Optional.of(requested);
        }
        return now.toLocalTime().isBefore(cutOff) ? Optional.of(today) : Optional.empty();
    }

    LocalDate today() {
        return ZonedDateTime.ofInstant(clock.instant(), zone).toLocalDate();
    }

    LocalTime cutOff() {
        return cutOff;
    }
}
