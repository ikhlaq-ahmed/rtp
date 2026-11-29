package com.example.rtp.lifecycle;

/** The lifecycle status of one RTP. See docs/plan.md "State machine" and GLOSSARY.md. */
public enum RtpStatus {
    RECEIVED(false),
    VALIDATION_FAILED(true),
    RTP_ACCEPTED(false),
    RTP_REJECTED(true),
    IN_PAIN001(false),
    /** Payment Outcome ACTC. */
    PAYMENT_ACCEPTED_TECH(false),
    /** Payment Outcome ACSC / ACCC. */
    SETTLED(true),
    PAYMENT_REJECTED(true),
    /** Past its SLA; not final (ADR-0002). */
    TIMED_OUT(false);

    private final boolean isFinal;

    RtpStatus(boolean isFinal) {
        this.isFinal = isFinal;
    }

    public boolean isFinal() {
        return isFinal;
    }
}
