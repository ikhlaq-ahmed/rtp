package com.example.rtp.outcome;

import java.util.List;

/** One OrgnlPmtInfAndSts. */
public record PmtInfReport(String orgnlPmtInfId, StatusInfo status, List<TxReport> txs) {

    public PmtInfReport {
        txs = List.copyOf(txs);
    }
}
