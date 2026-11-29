package com.example.rtp.reconciliation;

import com.example.rtp.lifecycle.RtpStatus;
import java.math.BigDecimal;
import java.util.Map;

/**
 * What the database knows about one Inbound File, the input to {@link ReconciliationCalculator}.
 *
 * @param declaredCount  Σ NbOfTxs over the file's Documents: what the creditor said it sent
 * @param declaredAmount Σ CtrlSum over the Documents; null when any Document had no CtrlSum
 * @param byStatus       the file's RTPs by current status
 */
public record FileFacts(long fileId, String fileStatus, int declaredCount, BigDecimal declaredAmount,
                        Map<RtpStatus, Tally> byStatus) {

    public FileFacts {
        byStatus = Map.copyOf(byStatus);
    }
}
