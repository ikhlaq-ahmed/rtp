package com.example.rtp.lifecycle;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * An RTP's status plus, when TIMED_OUT, the status it timed out from (ADR-0002).
 * The invariant mirrors the ck_rtp_timed_out_consistent constraint in V1.
 */
public record RtpState(RtpStatus status, RtpStatus timedOutFrom) {

    static final Set<RtpStatus> TIMEABLE =
            EnumSet.of(RtpStatus.RTP_ACCEPTED, RtpStatus.IN_PAIN001, RtpStatus.PAYMENT_ACCEPTED_TECH);

    public RtpState {
        Objects.requireNonNull(status, "status");
        if (status == RtpStatus.TIMED_OUT) {
            if (timedOutFrom == null || !TIMEABLE.contains(timedOutFrom)) {
                throw new IllegalArgumentException("TIMED_OUT requires a timeable origin, got " + timedOutFrom);
            }
        } else if (timedOutFrom != null) {
            throw new IllegalArgumentException(status + " must not carry timedOutFrom=" + timedOutFrom);
        }
    }

    public static RtpState of(RtpStatus status) {
        return new RtpState(status, null);
    }

    public static RtpState timedOut(RtpStatus origin) {
        return new RtpState(RtpStatus.TIMED_OUT, origin);
    }

    @Override
    public String toString() {
        return timedOutFrom == null ? status.name() : status + "(from " + timedOutFrom + ")";
    }
}
