package com.example.rtp.lifecycle;

/**
 * Published, inside the transaction, when a TIMED_OUT RTP moves on (ADR-0002), so whoever opened the
 * timeout's exception case can close it in the same transaction.
 */
public record RtpRecoveredFromTimeout(String instrId, RtpStatus timedOutFrom, RtpStatus to, String sourceMsgId) {
}
