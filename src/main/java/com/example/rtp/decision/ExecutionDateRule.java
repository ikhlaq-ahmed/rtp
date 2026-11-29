package com.example.rtp.decision;

import java.util.Optional;

/** DT01 (invalid date): no execution date, or a past one received after today's cut-off. */
class ExecutionDateRule implements DecisionRule {

    private final ExecutionDatePolicy policy;

    ExecutionDateRule(ExecutionDatePolicy policy) {
        this.policy = policy;
    }

    @Override
    public Optional<Rejection> evaluate(DecisionInput rtp) {
        if (policy.effectiveDate(rtp.reqdExctnDt()).isPresent()) {
            return Optional.empty();
        }
        String text = rtp.reqdExctnDt() == null
                ? "Requested execution date missing"
                : "Execution date " + rtp.reqdExctnDt() + " is past and the " + policy.cutOff() + " cut-off has passed";
        return Optional.of(new Rejection("DT01", text));
    }
}
