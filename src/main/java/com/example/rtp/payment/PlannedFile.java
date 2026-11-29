package com.example.rtp.payment;

import java.math.BigDecimal;
import java.util.List;

/** One pain.001 file: at most max-txs-per-file Payments across its PmtInf blocks. */
public record PlannedFile(String msgId, List<PlannedPmtInf> pmtInfs) {

    public int nbOfTxs() {
        return pmtInfs.stream().mapToInt(PlannedPmtInf::nbOfTxs).sum();
    }

    public BigDecimal ctrlSum() {
        return pmtInfs.stream().map(PlannedPmtInf::ctrlSum).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
