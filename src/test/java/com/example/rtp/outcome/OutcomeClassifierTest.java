package com.example.rtp.outcome;

import static com.example.rtp.lifecycle.RtpStatus.IN_PAIN001;
import static com.example.rtp.lifecycle.RtpStatus.PAYMENT_ACCEPTED_TECH;
import static com.example.rtp.lifecycle.RtpStatus.PAYMENT_REJECTED;
import static com.example.rtp.lifecycle.RtpStatus.RTP_ACCEPTED;
import static com.example.rtp.lifecycle.RtpStatus.SETTLED;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.lifecycle.RtpState;
import com.example.rtp.lifecycle.RtpStatus;
import com.example.rtp.outcome.OutcomeClassifier.Verdict;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/** ADR-0004: outcomes rank ACTC < ACSC | RJCT; at or below the current rank is stale, contradicting a final status conflicts. */
class OutcomeClassifierTest {

    static Stream<Arguments> cases() {
        return Stream.of(
                // forward moves
                Arguments.of(RtpState.of(IN_PAIN001), PAYMENT_ACCEPTED_TECH, Verdict.APPLY),
                Arguments.of(RtpState.of(IN_PAIN001), SETTLED, Verdict.APPLY),            // ACSC before ACTC
                Arguments.of(RtpState.of(IN_PAIN001), PAYMENT_REJECTED, Verdict.APPLY),
                Arguments.of(RtpState.of(PAYMENT_ACCEPTED_TECH), SETTLED, Verdict.APPLY),
                Arguments.of(RtpState.of(PAYMENT_ACCEPTED_TECH), PAYMENT_REJECTED, Verdict.APPLY),
                // stale
                Arguments.of(RtpState.of(PAYMENT_ACCEPTED_TECH), PAYMENT_ACCEPTED_TECH, Verdict.STALE),
                Arguments.of(RtpState.of(SETTLED), PAYMENT_ACCEPTED_TECH, Verdict.STALE),  // ACTC after ACSC
                Arguments.of(RtpState.of(SETTLED), SETTLED, Verdict.STALE),
                Arguments.of(RtpState.of(PAYMENT_REJECTED), PAYMENT_ACCEPTED_TECH, Verdict.STALE),
                Arguments.of(RtpState.of(PAYMENT_REJECTED), PAYMENT_REJECTED, Verdict.STALE),
                // conflicts
                Arguments.of(RtpState.of(SETTLED), PAYMENT_REJECTED, Verdict.CONFLICT),    // RJCT after ACSC
                Arguments.of(RtpState.of(PAYMENT_REJECTED), SETTLED, Verdict.CONFLICT),
                // TIMED_OUT ranks as the status it timed out from (ADR-0002)
                Arguments.of(RtpState.timedOut(IN_PAIN001), PAYMENT_ACCEPTED_TECH, Verdict.APPLY),
                Arguments.of(RtpState.timedOut(IN_PAIN001), SETTLED, Verdict.APPLY),
                Arguments.of(RtpState.timedOut(PAYMENT_ACCEPTED_TECH), PAYMENT_ACCEPTED_TECH, Verdict.STALE),
                Arguments.of(RtpState.timedOut(PAYMENT_ACCEPTED_TECH), PAYMENT_REJECTED, Verdict.APPLY),
                // never in a pain.001: the table must reject it, loudly
                Arguments.of(RtpState.of(RTP_ACCEPTED), SETTLED, Verdict.INVALID),
                Arguments.of(RtpState.timedOut(RTP_ACCEPTED), PAYMENT_ACCEPTED_TECH, Verdict.INVALID));
    }

    @ParameterizedTest(name = "{0} + {1} -> {2}")
    @MethodSource("cases")
    void classifies(RtpState current, RtpStatus target, Verdict expected) {
        assertThat(OutcomeClassifier.classify(current, target)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(nullValues = "-", value = {
            "ACTC, PAYMENT_ACCEPTED_TECH", "ACCP, PAYMENT_ACCEPTED_TECH", "ACSP, PAYMENT_ACCEPTED_TECH",
            "ACWC, PAYMENT_ACCEPTED_TECH", "ACSC, SETTLED", "RJCT, PAYMENT_REJECTED",
            "PDNG, -", "RCVD, -", "PART, -", "-, -"})
    void mapsIsoCodesToTargets(String code, RtpStatus target) {
        assertThat(OutcomeClassifier.target(code)).isEqualTo(java.util.Optional.ofNullable(target));
    }
}
