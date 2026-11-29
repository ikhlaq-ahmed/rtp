package com.example.rtp.decision;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

/** AEXR (already expired RTP): the creditor's expiry date and time has passed. */
class ExpiryRule implements DecisionRule {

    private final Clock clock;

    ExpiryRule(Clock clock) {
        this.clock = clock;
    }

    @Override
    public Optional<Rejection> evaluate(DecisionInput rtp) {
        LocalDateTime nowUtc = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        if (rtp.xpryDtTm() != null && rtp.xpryDtTm().isBefore(nowUtc)) {
            return Optional.of(new Rejection("AEXR", "RTP expired at " + rtp.xpryDtTm() + " UTC"));
        }
        return Optional.empty();
    }
}
