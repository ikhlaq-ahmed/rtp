package com.example.rtp.reconciliation;

import com.example.rtp.lifecycle.RtpStatus;

/** The terms on the right-hand side of the reconciliation equation. */
public enum Bucket {
    VALIDATION_FAILED,
    RTP_REJECTED,
    SETTLED,
    PAYMENT_REJECTED,
    /** Every non-final status, TIMED_OUT included (ADR-0002). */
    PENDING;

    static Bucket of(RtpStatus status) {
        return switch (status) {
            case VALIDATION_FAILED -> VALIDATION_FAILED;
            case RTP_REJECTED -> RTP_REJECTED;
            case SETTLED -> SETTLED;
            case PAYMENT_REJECTED -> PAYMENT_REJECTED;
            case RECEIVED, RTP_ACCEPTED, IN_PAIN001, PAYMENT_ACCEPTED_TECH, TIMED_OUT -> PENDING;
        };
    }
}
