package com.example.rtp.payment;

import java.math.BigDecimal;

/**
 * One Payment to put into a pain.001: an accepted RTP. {@code instrId} is ours; {@code endToEndId}
 * is the creditor's and passes through unchanged (plan rule 1).
 */
public record PaymentLine(
        String instrId,
        String endToEndId,
        BigDecimal amount,
        PaymentGroupKey key,
        String debtorName,
        String creditorName,
        String creditorIban,
        String creditorAgentBic,
        String remittanceText,
        String creditorReference) {

    public PaymentLine withEndToEndId(String v) {
        return new PaymentLine(instrId, v, amount, key, debtorName, creditorName, creditorIban, creditorAgentBic,
                remittanceText, creditorReference);
    }

    public PaymentLine withAmount(String v) {
        return new PaymentLine(instrId, endToEndId, new BigDecimal(v), key, debtorName, creditorName, creditorIban,
                creditorAgentBic, remittanceText, creditorReference);
    }
}
