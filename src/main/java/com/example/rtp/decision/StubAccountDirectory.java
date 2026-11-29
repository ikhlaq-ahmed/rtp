package com.example.rtp.decision;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/** Accounts from configuration. For tests and local runs only: enabled by rtp.decision.account-directory=stub. */
class StubAccountDirectory implements AccountDirectory {

    private final Map<String, AccountStatus> accounts;

    StubAccountDirectory(Map<String, AccountStatus> accounts) {
        this.accounts = accounts.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(e -> normalise(e.getKey()), Map.Entry::getValue));
    }

    @Override
    public Optional<AccountStatus> lookup(String iban) {
        return Optional.ofNullable(accounts.get(normalise(iban)));
    }

    private static String normalise(String iban) {
        return iban == null ? "" : iban.replace(" ", "").toUpperCase(Locale.ROOT);
    }
}
