package com.example.rtp.lifecycle;

/** A transition the table does not allow. Terminal: never retried. */
public class InvalidTransitionException extends RuntimeException {

    private final RtpState from;
    private final RtpStatus to;

    public InvalidTransitionException(RtpState from, RtpStatus to) {
        super("Invalid RTP transition " + from + " -> " + to);
        this.from = from;
        this.to = to;
    }

    public RtpState from() {
        return from;
    }

    public RtpStatus to() {
        return to;
    }
}
