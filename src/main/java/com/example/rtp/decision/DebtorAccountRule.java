package com.example.rtp.decision;

import java.util.Optional;

/** AC01 missing or not on our book, AC04 closed, AC06 blocked. */
class DebtorAccountRule implements DecisionRule {

    private final AccountDirectory accounts;

    DebtorAccountRule(AccountDirectory accounts) {
        this.accounts = accounts;
    }

    @Override
    public Optional<Rejection> evaluate(DecisionInput rtp) {
        if (rtp.debtorIban() == null || rtp.debtorIban().isBlank()) {
            return Optional.of(new Rejection("AC01", "Debtor account (IBAN) missing"));
        }
        Optional<AccountStatus> status = accounts.lookup(rtp.debtorIban());
        if (status.isEmpty()) {
            return Optional.of(new Rejection("AC01", "Debtor account is not held with us"));
        }
        return switch (status.get()) {
            case OPEN -> Optional.empty();
            case CLOSED -> Optional.of(new Rejection("AC04", "Debtor account closed"));
            case BLOCKED -> Optional.of(new Rejection("AC06", "Debtor account blocked"));
        };
    }
}
