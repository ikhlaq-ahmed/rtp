package com.example.rtp.reconciliation;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * The reconciliation of one Inbound File:
 * {@code received = validation_failed + rtp_rejected + settled + payment_rejected + pending}, for counts and amounts.
 *
 * @param received         Σ NbOfTxs declared in the file
 * @param declaredAmount   Σ CtrlSum declared in the file, null if any Document omitted it
 * @param buckets          right-hand side of the equation; empty for a rejected file
 * @param countDifference  received minus Σ bucket counts
 * @param amountDifference declared amount minus Σ bucket amounts; null unless the amount was checked
 * @param settledAmount    Σ settled, reported separately
 * @param complete         nothing pending and nothing unbalanced: the file needs no more attention
 */
public record Reconciliation(long fileId, String fileStatus, int received, BigDecimal declaredAmount,
                             Map<Bucket, Tally> buckets, Check countCheck, int countDifference, Check amountCheck,
                             BigDecimal amountDifference, BigDecimal settledAmount, boolean complete) {

    public enum Check {
        BALANCED,
        UNBALANCED,
        /** The amount can't be checked: no CtrlSum, or an RTP without a readable amount. */
        NOT_CHECKED,
        /** A rejected file: it doesn't enter the equation. */
        NOT_APPLICABLE
    }

    public Reconciliation {
        // Kept in equation order for logs and JSON.
        buckets = buckets.isEmpty() ? Map.of() : Collections.unmodifiableMap(new EnumMap<>(buckets));
    }

    public boolean balanced() {
        return countCheck != Check.UNBALANCED && amountCheck != Check.UNBALANCED;
    }
}
