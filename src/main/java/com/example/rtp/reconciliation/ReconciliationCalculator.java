package com.example.rtp.reconciliation;

import com.example.rtp.reconciliation.Reconciliation.Check;
import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.Map;

/** The reconciliation arithmetic (docs/plan.md "Reconciliation"). Pure. */
public final class ReconciliationCalculator {

    private ReconciliationCalculator() {
    }

    public static Reconciliation reconcile(FileFacts facts) {
        if (!"ACCEPTED".equals(facts.fileStatus())) {
            return new Reconciliation(facts.fileId(), facts.fileStatus(), facts.declaredCount(), facts.declaredAmount(),
                    Map.of(), Check.NOT_APPLICABLE, 0, Check.NOT_APPLICABLE, null, BigDecimal.ZERO,
                    !"RECEIVED".equals(facts.fileStatus()));
        }

        Map<Bucket, Tally> buckets = new EnumMap<>(Bucket.class);
        for (Bucket b : Bucket.values()) {
            buckets.put(b, Tally.ZERO);
        }
        facts.byStatus().forEach((status, tally) -> buckets.merge(Bucket.of(status), tally, Tally::plus));
        Tally total = buckets.values().stream().reduce(Tally.ZERO, Tally::plus);

        int countDifference = facts.declaredCount() - total.count();
        Check countCheck = countDifference == 0 ? Check.BALANCED : Check.UNBALANCED;

        BigDecimal amountDifference = null;
        Check amountCheck;
        if (facts.declaredAmount() == null || total.unknownAmounts() > 0) {
            amountCheck = Check.NOT_CHECKED;
        } else {
            amountDifference = facts.declaredAmount().subtract(total.amount());
            amountCheck = amountDifference.signum() == 0 ? Check.BALANCED : Check.UNBALANCED;
        }

        boolean complete = buckets.get(Bucket.PENDING).count() == 0
                && countCheck == Check.BALANCED && amountCheck != Check.UNBALANCED;
        return new Reconciliation(facts.fileId(), facts.fileStatus(), facts.declaredCount(), facts.declaredAmount(),
                buckets, countCheck, countDifference, amountCheck, amountDifference,
                buckets.get(Bucket.SETTLED).amount(), complete);
    }
}
