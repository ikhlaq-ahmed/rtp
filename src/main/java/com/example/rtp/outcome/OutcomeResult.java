package com.example.rtp.outcome;

import java.util.Collection;
import java.util.Comparator;

/** What became of one {@link ResolvedOutcome}; stored in payment_outcome.result. */
public enum OutcomeResult {
    // Declared from least to most attention-worthy: a message's result is its highest item.
    NO_CHANGE,
    SUPERSEDED,
    APPLIED,
    CONFLICT,
    UNMATCHED;

    /** The message-level result: the most attention-worthy item, NO_CHANGE for an empty message. */
    static OutcomeResult summarise(Collection<OutcomeResult> items) {
        return items.stream().max(Comparator.naturalOrder()).orElse(NO_CHANGE);
    }
}
