package com.example.rtp.outcome;

/** Published after a pain.002 has been applied and committed; reconciliation (Phase 6) listens for it. */
public record PaymentOutcomesApplied(String pain002MsgId, String pain001MsgId, int applied) {
}
