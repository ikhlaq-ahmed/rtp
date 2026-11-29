package com.example.rtp.decision;

import java.util.Optional;

/** AC03: without a creditor IBAN there is nothing to pay to. */
class CreditorAccountRule implements DecisionRule {

    @Override
    public Optional<Rejection> evaluate(DecisionInput rtp) {
        if (rtp.creditorIban() == null || rtp.creditorIban().isBlank()) {
            return Optional.of(new Rejection("AC03", "Creditor account (IBAN) missing"));
        }
        return Optional.empty();
    }
}
