package com.example.rtp.outcome;

/** A Payment as we sent it in a pain.001: our InstrId, the PmtInf it went in, the creditor's EndToEndId. */
public record PaymentRef(String instrId, String pmtInfId, String endToEndId) {
}
