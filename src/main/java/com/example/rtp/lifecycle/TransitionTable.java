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

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The only definition of legal RTP transitions. Anything not listed throws; nothing is silently ignored.
 * Stale and conflicting Payment Outcomes are classified before reaching this table (ADR-0004).
 */
public final class TransitionTable {

    private static final Map<RtpStatus, Set<RtpStatus>> ALLOWED = new EnumMap<>(RtpStatus.class);

    static {
        ALLOWED.put(RECEIVED, EnumSet.of(VALIDATION_FAILED, RTP_ACCEPTED, RTP_REJECTED));
        ALLOWED.put(RTP_ACCEPTED, EnumSet.of(IN_PAIN001, TIMED_OUT));
        // ACSC or RJCT may arrive without a preceding ACTC.
        ALLOWED.put(IN_PAIN001, EnumSet.of(PAYMENT_ACCEPTED_TECH, SETTLED, PAYMENT_REJECTED, TIMED_OUT));
        ALLOWED.put(PAYMENT_ACCEPTED_TECH, EnumSet.of(SETTLED, PAYMENT_REJECTED, TIMED_OUT));
        for (RtpStatus status : RtpStatus.values()) {
            if (status.isFinal()) {
                ALLOWED.put(status, EnumSet.noneOf(RtpStatus.class));
            }
        }
        // TIMED_OUT has no row: it borrows its origin's row (minus TIMED_OUT), see allowedFrom.
    }

    private TransitionTable() {
    }

    public static boolean isAllowed(RtpState current, RtpStatus target) {
        return allowedFrom(current).contains(target);
    }

    /** Returns the state after moving to {@code target}, or throws {@link InvalidTransitionException}. */
    public static RtpState next(RtpState current, RtpStatus target) {
        if (!isAllowed(current, target)) {
            throw new InvalidTransitionException(current, target);
        }
        return target == TIMED_OUT ? RtpState.timedOut(current.status()) : RtpState.of(target);
    }

    private static Set<RtpStatus> allowedFrom(RtpState current) {
        if (current.status() == TIMED_OUT) {
            Set<RtpStatus> borrowed = EnumSet.copyOf(ALLOWED.get(current.timedOutFrom()));
            borrowed.remove(TIMED_OUT);
            return borrowed;
        }
        return ALLOWED.get(current.status());
    }
}
