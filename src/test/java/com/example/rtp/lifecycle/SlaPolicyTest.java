package com.example.rtp.lifecycle;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.shared.BusinessCalendar;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.Test;

/** SLA defaults from docs/plan.md: 15 min, 2 h, end of the business day after the execution date. */
class SlaPolicyTest {

    static final Instant NOW = Instant.parse("2026-11-30T09:00:00Z"); // Monday, 10:00 in Brussels

    final SlaPolicy sla = new SlaPolicy(Duration.ofMinutes(15), Duration.ofHours(2), ZoneId.of("Europe/Brussels"),
            new BusinessCalendar());

    @Test
    void acceptedRtpMustBeInAPain001Within15Minutes() {
        assertThat(sla.deadline(RtpStatus.RTP_ACCEPTED, NOW, null)).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
    }

    @Test
    void paymentMustBeAcknowledgedWithin2Hours() {
        assertThat(sla.deadline(RtpStatus.IN_PAIN001, NOW, LocalDate.of(2026, 11, 30)))
                .isEqualTo(NOW.plus(Duration.ofHours(2)));
    }

    @Test
    void technicallyAcceptedPaymentMustSettleByTheEndOfTheNextBusinessDay() {
        // Executes Friday 4 Dec; next business day Monday 7 Dec; ends at midnight Brussels (23:00 UTC in winter).
        assertThat(sla.deadline(RtpStatus.PAYMENT_ACCEPTED_TECH, NOW, LocalDate.of(2026, 12, 4)))
                .isEqualTo(Instant.parse("2026-12-07T23:00:00Z"));
    }

    @Test
    void withoutAnExecutionDateTodayCounts() {
        assertThat(sla.deadline(RtpStatus.PAYMENT_ACCEPTED_TECH, NOW, null))
                .isEqualTo(Instant.parse("2026-12-01T23:00:00Z"));
    }

    @ParameterizedTest
    @EnumSource(value = RtpStatus.class, names = {"RECEIVED", "VALIDATION_FAILED", "RTP_REJECTED", "SETTLED",
            "PAYMENT_REJECTED", "TIMED_OUT"})
    void otherStatusesHaveNoDeadline(RtpStatus status) {
        assertThat(sla.deadline(status, NOW, LocalDate.of(2026, 11, 30))).isNull();
    }
}
