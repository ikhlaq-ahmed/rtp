package com.example.rtp.decision;

import java.math.BigDecimal;
import java.util.Optional;

/** AM02 (not allowed amount): above the per-RTP limit. */
class AmountLimitRule implements DecisionRule {

    private final BigDecimal maxAmount;

    AmountLimitRule(BigDecimal maxAmount) {
        this.maxAmount = maxAmount;
    }

    @Override
    public Optional<Rejection> evaluate(DecisionInput rtp) {
        if (rtp.amount() != null && rtp.amount().compareTo(maxAmount) > 0) {
            return Optional.of(new Rejection("AM02",
                    "Amount " + rtp.amount().toPlainString() + " exceeds the limit of " + maxAmount.toPlainString()));
        }
        return Optional.empty();
    }
}
