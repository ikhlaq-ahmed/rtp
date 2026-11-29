package com.example.rtp.outcome;

import static com.example.rtp.lifecycle.RtpStatus.IN_PAIN001;
import static com.example.rtp.lifecycle.RtpStatus.PAYMENT_ACCEPTED_TECH;
import static com.example.rtp.lifecycle.RtpStatus.PAYMENT_REJECTED;
import static com.example.rtp.lifecycle.RtpStatus.SETTLED;
import static com.example.rtp.lifecycle.RtpStatus.TIMED_OUT;

import com.example.rtp.lifecycle.RtpState;
import com.example.rtp.lifecycle.RtpStatus;
import com.example.rtp.lifecycle.TransitionTable;
import java.util.Map;
import java.util.Optional;

/**
 * Classifies a Payment Outcome before it reaches the state machine (ADR-0004). Pure.
 * Outcomes rank ACTC &lt; ACSC | RJCT; a TIMED_OUT RTP ranks as the status it timed out from (ADR-0002).
 */
public final class OutcomeClassifier {

    public enum Verdict {
        /** Move the RTP forward. */
        APPLY,
        /** A Stale Outcome: recorded as SUPERSEDED, no transition attempted. */
        STALE,
        /** A Conflicting Outcome: contradicts a final status; exception case, status kept. */
        CONFLICT,
        /** Anything else the transition table forbids; the caller lets it throw. */
        INVALID
    }

    private static final Map<String, RtpStatus> TARGETS = Map.of(
            "ACTC", PAYMENT_ACCEPTED_TECH,
            "ACCP", PAYMENT_ACCEPTED_TECH,
            "ACSP", PAYMENT_ACCEPTED_TECH,
            "ACWC", PAYMENT_ACCEPTED_TECH,
            "ACSC", SETTLED,
            "RJCT", PAYMENT_REJECTED);

    private static final Map<RtpStatus, Integer> RANK = Map.of(
            IN_PAIN001, 1, PAYMENT_ACCEPTED_TECH, 2, SETTLED, 3, PAYMENT_REJECTED, 3);

    private OutcomeClassifier() {
    }

    /** The status an ISO code moves a Payment to; empty for codes that report nothing new (PDNG, RCVD, PART). */
    public static Optional<RtpStatus> target(String isoCode) {
        return Optional.ofNullable(isoCode == null ? null : TARGETS.get(isoCode));
    }

    public static Verdict classify(RtpState current, RtpStatus target) {
        RtpStatus effective = current.status() == TIMED_OUT ? current.timedOutFrom() : current.status();
        Integer currentRank = RANK.get(effective);
        if (currentRank != null) {
            if (effective.isFinal() && target.isFinal() && target != effective) {
                return Verdict.CONFLICT;
            }
            if (RANK.get(target) <= currentRank) {
                return Verdict.STALE;
            }
        }
        return TransitionTable.isAllowed(current, target) ? Verdict.APPLY : Verdict.INVALID;
    }
}
