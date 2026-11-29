package com.example.rtp.reporting;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.lifecycle.RtpStatus;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * What a Status Report says about an RTP in each status. Internal steps (IN_PAIN001, PAYMENT_ACCEPTED_TECH,
 * TIMED_OUT) still report the Decision; Payment Outcomes are reported only when the flag is on.
 */
class ReportedStatusTest {

    @ParameterizedTest(name = "{0}, outcomes {1} -> {2}")
    @CsvSource(nullValues = "-", value = {
            "RECEIVED,              true,  -",
            "VALIDATION_FAILED,     true,  VALIDATION_FAILED",
            "RTP_REJECTED,          true,  RTP_REJECTED",
            "RTP_ACCEPTED,          true,  RTP_ACCEPTED",
            "IN_PAIN001,            true,  RTP_ACCEPTED",
            "PAYMENT_ACCEPTED_TECH, true,  RTP_ACCEPTED",
            "TIMED_OUT,             true,  RTP_ACCEPTED",
            "SETTLED,               true,  SETTLED",
            "PAYMENT_REJECTED,      true,  PAYMENT_REJECTED",
            "SETTLED,               false, RTP_ACCEPTED",
            "PAYMENT_REJECTED,      false, RTP_ACCEPTED",
            "RTP_ACCEPTED,          false, RTP_ACCEPTED",
            "RECEIVED,              false, -"})
    void reportsTheDecisionAndOptionallyTheOutcome(RtpStatus current, boolean outcomes, RtpStatus expected) {
        assertThat(ReportedStatus.of(current, outcomes).orElse(null)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            "RTP_ACCEPTED, ACCP", "VALIDATION_FAILED, RJCT", "RTP_REJECTED, RJCT",
            "SETTLED, ACSC", "PAYMENT_REJECTED, RJCT"})
    void isoCodes(RtpStatus reported, String code) {
        assertThat(ReportedStatus.isoCode(reported)).isEqualTo(code);
    }
}
