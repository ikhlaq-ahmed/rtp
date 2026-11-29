package com.example.rtp.decision;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** What the rules see of one RECEIVED RTP. {@code xpryDtTm} is UTC. */
public record DecisionInput(
        String instrId,
        String sourceMsgId,
        String debtorIban,
        String creditorIban,
        String creditorAgentBic,
        String endToEndId,
        BigDecimal amount,
        LocalDate reqdExctnDt,
        LocalDateTime xpryDtTm) {

    public DecisionInput withDebtorIban(String v) {
        return new DecisionInput(instrId, sourceMsgId, v, creditorIban, creditorAgentBic, endToEndId, amount, reqdExctnDt, xpryDtTm);
    }

    public DecisionInput withCreditorIban(String v) {
        return new DecisionInput(instrId, sourceMsgId, debtorIban, v, creditorAgentBic, endToEndId, amount, reqdExctnDt, xpryDtTm);
    }

    public DecisionInput withCreditorAgentBic(String v) {
        return new DecisionInput(instrId, sourceMsgId, debtorIban, creditorIban, v, endToEndId, amount, reqdExctnDt, xpryDtTm);
    }

    public DecisionInput withAmount(BigDecimal v) {
        return new DecisionInput(instrId, sourceMsgId, debtorIban, creditorIban, creditorAgentBic, endToEndId, v, reqdExctnDt, xpryDtTm);
    }

    public DecisionInput withReqdExctnDt(LocalDate v) {
        return new DecisionInput(instrId, sourceMsgId, debtorIban, creditorIban, creditorAgentBic, endToEndId, amount, v, xpryDtTm);
    }

    public DecisionInput withXpryDtTm(LocalDateTime v) {
        return new DecisionInput(instrId, sourceMsgId, debtorIban, creditorIban, creditorAgentBic, endToEndId, amount, reqdExctnDt, v);
    }
}
