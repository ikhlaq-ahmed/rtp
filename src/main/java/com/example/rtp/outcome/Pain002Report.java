package com.example.rtp.outcome;

import java.util.List;

/**
 * A pain.002 reduced to what reconciliation needs: the references and the status at each level.
 * Bounded by the size of the pain.001 it answers (at most rtp.payment.max-txs-per-file Payments).
 */
public record Pain002Report(String msgId, String orgnlMsgId, String orgnlMsgNmId, StatusInfo group,
                            List<PmtInfReport> pmtInfs) {

    public Pain002Report {
        pmtInfs = List.copyOf(pmtInfs);
    }
}
