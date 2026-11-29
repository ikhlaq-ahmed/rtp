package com.example.rtp.lifecycle;

import static com.example.rtp.lifecycle.RtpStatus.IN_PAIN001;
import static com.example.rtp.lifecycle.RtpStatus.PAYMENT_ACCEPTED_TECH;
import static com.example.rtp.lifecycle.RtpStatus.PAYMENT_REJECTED;
import static com.example.rtp.lifecycle.RtpStatus.RECEIVED;
import static com.example.rtp.lifecycle.RtpStatus.RTP_ACCEPTED;
import static com.example.rtp.lifecycle.RtpStatus.RTP_REJECTED;
import static com.example.rtp.lifecycle.RtpStatus.SETTLED;
import static com.example.rtp.lifecycle.RtpStatus.TIMED_OUT;
import static com.example.rtp.lifecycle.RtpStatus.VALIDATION_FAILED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The expected table is written out here independently of the implementation, straight from
 * docs/plan.md, so a change to the production table has to be made twice on purpose.
 */
class TransitionTableTest {

    private static final Map<RtpStatus, Set<RtpStatus>> EXPECTED = Map.of(
            RECEIVED, EnumSet.of(VALIDATION_FAILED, RTP_ACCEPTED, RTP_REJECTED),
            RTP_ACCEPTED, EnumSet.of(IN_PAIN001, TIMED_OUT),
            IN_PAIN001, EnumSet.of(PAYMENT_ACCEPTED_TECH, SETTLED, PAYMENT_REJECTED, TIMED_OUT),
            PAYMENT_ACCEPTED_TECH, EnumSet.of(SETTLED, PAYMENT_REJECTED, TIMED_OUT),
            VALIDATION_FAILED, EnumSet.noneOf(RtpStatus.class),
            RTP_REJECTED, EnumSet.noneOf(RtpStatus.class),
            SETTLED, EnumSet.noneOf(RtpStatus.class),
            PAYMENT_REJECTED, EnumSet.noneOf(RtpStatus.class));

    private static final Set<RtpStatus> TIMEABLE = EnumSet.of(RTP_ACCEPTED, IN_PAIN001, PAYMENT_ACCEPTED_TECH);

    static Stream<Arguments> everyPairFromAnOrdinaryState() {
        List<Arguments> pairs = new ArrayList<>();
        for (RtpStatus from : EXPECTED.keySet()) {
            for (RtpStatus to : RtpStatus.values()) {
                pairs.add(Arguments.of(from, to, EXPECTED.get(from).contains(to)));
            }
        }
        return pairs.stream();
    }

    @ParameterizedTest(name = "{0} -> {1} allowed={2}")
    @MethodSource("everyPairFromAnOrdinaryState")
    void ordinaryStatesFollowThePlannedTable(RtpStatus from, RtpStatus to, boolean allowed) {
        RtpState current = RtpState.of(from);

        assertThat(TransitionTable.isAllowed(current, to)).isEqualTo(allowed);
        if (allowed) {
            RtpState next = TransitionTable.next(current, to);
            assertThat(next.status()).isEqualTo(to);
            assertThat(next.timedOutFrom()).isEqualTo(to == TIMED_OUT ? from : null);
        } else {
            assertThatThrownBy(() -> TransitionTable.next(current, to))
                    .isInstanceOf(InvalidTransitionException.class)
                    .hasMessageContaining(from.name())
                    .hasMessageContaining(to.name());
        }
    }

    static Stream<Arguments> everyPairFromTimedOut() {
        List<Arguments> pairs = new ArrayList<>();
        for (RtpStatus origin : TIMEABLE) {
            for (RtpStatus to : RtpStatus.values()) {
                boolean allowed = to != TIMED_OUT && EXPECTED.get(origin).contains(to);
                pairs.add(Arguments.of(origin, to, allowed));
            }
        }
        return pairs.stream();
    }

    @ParameterizedTest(name = "TIMED_OUT(from {0}) -> {1} allowed={2}")
    @MethodSource("everyPairFromTimedOut")
    void timedOutAllowsWhatItsOriginAllowedExceptTimingOutAgain(RtpStatus origin, RtpStatus to, boolean allowed) {
        RtpState current = RtpState.timedOut(origin);

        assertThat(TransitionTable.isAllowed(current, to)).isEqualTo(allowed);
        if (allowed) {
            RtpState next = TransitionTable.next(current, to);
            assertThat(next).isEqualTo(RtpState.of(to));
        } else {
            assertThatThrownBy(() -> TransitionTable.next(current, to))
                    .isInstanceOf(InvalidTransitionException.class);
        }
    }

    @Test
    void aTimedOutPaymentCanStillSettleWhenTheLatePain002Arrives() {
        RtpState stuck = TransitionTable.next(RtpState.of(PAYMENT_ACCEPTED_TECH), TIMED_OUT);

        assertThat(TransitionTable.next(stuck, SETTLED)).isEqualTo(RtpState.of(SETTLED));
    }

    @Test
    void timedOutStateRequiresTheStateItTimedOutFrom() {
        assertThatThrownBy(() -> new RtpState(TIMED_OUT, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @EnumSource(value = RtpStatus.class, names = {"RECEIVED", "VALIDATION_FAILED", "RTP_REJECTED", "SETTLED", "PAYMENT_REJECTED", "TIMED_OUT"})
    void onlyTimeableStatesCanBeTimedOutFrom(RtpStatus origin) {
        assertThatThrownBy(() -> RtpState.timedOut(origin)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ordinaryStateMustNotCarryATimedOutOrigin() {
        assertThatThrownBy(() -> new RtpState(IN_PAIN001, RTP_ACCEPTED)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @EnumSource(RtpStatus.class)
    void finalStatesAreExactlyTheFourEndStates(RtpStatus status) {
        boolean expectedFinal = EnumSet.of(VALIDATION_FAILED, RTP_REJECTED, SETTLED, PAYMENT_REJECTED).contains(status);

        assertThat(status.isFinal()).isEqualTo(expectedFinal);
    }
}
