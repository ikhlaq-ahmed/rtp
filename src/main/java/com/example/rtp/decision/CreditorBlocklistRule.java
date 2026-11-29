package com.example.rtp.decision;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** MS03 (reason not specified, agent generated): the creditor's IBAN or agent BIC is on our blocklist. */
class CreditorBlocklistRule implements DecisionRule {

    private final Set<String> blocked;

    CreditorBlocklistRule(Set<String> blocked) {
        this.blocked = blocked.stream().map(CreditorBlocklistRule::normalise).collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public Optional<Rejection> evaluate(DecisionInput rtp) {
        if (blocked.contains(normalise(rtp.creditorIban())) || blocked.contains(normalise(rtp.creditorAgentBic()))) {
            return Optional.of(new Rejection("MS03", "Creditor not accepted"));
        }
        return Optional.empty();
    }

    private static String normalise(String id) {
        return id == null ? "" : id.replace(" ", "").toUpperCase(Locale.ROOT);
    }
}
