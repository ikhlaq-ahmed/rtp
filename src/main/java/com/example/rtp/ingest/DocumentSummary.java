package com.example.rtp.ingest;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

/**
 * What the precheck learned about one pain.013 Document: its GrpHdr, the totals it actually
 * contains, and the schema errors pinned to individual transactions (by position in the Document).
 */
public record DocumentSummary(
        int ordinal,
        String msgId,
        String creDtTm,
        String initgPtyKey,
        String declaredNbOfTxs,
        BigDecimal declaredCtrlSum,
        int countedTxs,
        BigDecimal countedSum,
        Map<Integer, String> txErrors) {

    public Optional<ControlTotalsMismatch> controlTotalsMismatch() {
        if (!sameCount()) {
            return Optional.of(new ControlTotalsMismatch("AM18",
                    "NbOfTxs " + declaredNbOfTxs + " does not match counted " + countedTxs));
        }
        if (declaredCtrlSum != null && declaredCtrlSum.compareTo(countedSum) != 0) {
            return Optional.of(new ControlTotalsMismatch("AM10",
                    "CtrlSum " + declaredCtrlSum.toPlainString() + " does not match counted " + countedSum.toPlainString()));
        }
        return Optional.empty();
    }

    private boolean sameCount() {
        try {
            return declaredNbOfTxs != null && Long.parseLong(declaredNbOfTxs.trim()) == countedTxs;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
