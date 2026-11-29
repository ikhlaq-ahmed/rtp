package com.example.rtp.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** TARGET2 closing days: weekends, 1 Jan, Good Friday, Easter Monday, 1 May, 25 and 26 Dec. */
class BusinessCalendarTest {

    final BusinessCalendar calendar = new BusinessCalendar();

    @ParameterizedTest(name = "{0} business day: {1}")
    @CsvSource({
            "2026-11-30, true",   // Monday
            "2026-11-28, false",  // Saturday
            "2026-11-29, false",  // Sunday
            "2026-01-01, false",
            "2026-04-03, false",  // Good Friday 2026
            "2026-04-06, false",  // Easter Monday 2026
            "2027-03-26, false",  // Good Friday 2027
            "2027-03-29, false",  // Easter Monday 2027
            "2026-05-01, false",
            "2026-12-25, false",
            "2026-12-26, false",  // Saturday anyway
            "2027-12-24, true",
            "2026-04-02, true"})
    void knowsClosingDays(LocalDate date, boolean open) {
        assertThat(calendar.isBusinessDay(date)).isEqualTo(open);
    }

    @ParameterizedTest(name = "after {0}: {1}")
    @CsvSource({
            "2026-11-30, 2026-12-01",  // Mon -> Tue
            "2026-11-27, 2026-11-30",  // Fri -> Mon
            "2026-11-28, 2026-11-30",  // Sat -> Mon
            "2026-12-24, 2026-12-28",  // Thu -> over Christmas and the weekend
            "2026-04-02, 2026-04-07"}) // Thu -> over Easter
    void nextBusinessDay(LocalDate from, LocalDate expected) {
        assertThat(calendar.nextBusinessDayAfter(from)).isEqualTo(expected);
    }
}
