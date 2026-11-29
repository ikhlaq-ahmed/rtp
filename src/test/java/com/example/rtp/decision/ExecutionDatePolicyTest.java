package com.example.rtp.decision;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

class ExecutionDatePolicyTest {

    static final ZoneId BRUSSELS = ZoneId.of("Europe/Brussels");
    static final LocalDate TODAY = LocalDate.of(2026, 11, 30);

    @Test
    void futureDateIsKept() {
        assertThat(policyAt("10:00").effectiveDate(TODAY.plusDays(3))).contains(TODAY.plusDays(3));
    }

    @Test
    void todayIsKept() {
        assertThat(policyAt("16:30").effectiveDate(TODAY)).contains(TODAY);
    }

    @Test
    void pastDateBeforeCutOffMovesToToday() {
        assertThat(policyAt("14:59").effectiveDate(TODAY.minusDays(2))).contains(TODAY);
    }

    @Test
    void pastDateAtOrAfterCutOffHasNoEffectiveDate() {
        assertThat(policyAt("15:00").effectiveDate(TODAY.minusDays(1))).isEmpty();
    }

    @Test
    void missingDateHasNoEffectiveDate() {
        assertThat(policyAt("10:00").effectiveDate(null)).isEmpty();
    }

    @Test
    void todayIsTheBusinessZonesDateNotUtc() {
        // 23:30 UTC on the 29th is already the 30th in Brussels.
        Clock lateUtc = Clock.fixed(ZonedDateTime.of(TODAY.minusDays(1), LocalTime.of(23, 30), ZoneId.of("UTC")).toInstant(), BRUSSELS);
        ExecutionDatePolicy policy = new ExecutionDatePolicy(lateUtc, BRUSSELS, LocalTime.of(15, 0));

        assertThat(policy.today()).isEqualTo(TODAY);
    }

    private static ExecutionDatePolicy policyAt(String localTime) {
        Clock clock = Clock.fixed(ZonedDateTime.of(TODAY, LocalTime.parse(localTime), BRUSSELS).toInstant(), BRUSSELS);
        return new ExecutionDatePolicy(clock, BRUSSELS, LocalTime.of(15, 0));
    }
}
