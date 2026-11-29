package com.example.rtp.outcome;

/** One TxInfAndSts: the references the Payment App echoed and its own status (possibly none). */
public record TxReport(String stsId, String orgnlInstrId, String orgnlEndToEndId, StatusInfo status) {
}
