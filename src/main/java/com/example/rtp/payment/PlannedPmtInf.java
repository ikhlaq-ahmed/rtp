package com.example.rtp.payment;

import java.math.BigDecimal;
import java.util.List;

/** One PmtInf block: one group key, no EndToEndId twice (ADR-0003). */
public record PlannedPmtInf(String pmtInfId, PaymentGroupKey key, List<PaymentLine> lines) {

    public int nbOfTxs() {
        return lines.size();
    }

    public BigDecimal ctrlSum() {
        return lines.stream().map(PaymentLine::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
