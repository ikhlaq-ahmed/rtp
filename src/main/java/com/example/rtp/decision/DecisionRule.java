package com.example.rtp.decision;

import java.util.List;
import java.util.Optional;

/**
 * One business rule of the automatic Decision. Rules run in a fixed order and the first
 * rejection wins, so its reason code is the one reported. The order is set in DecisionConfig.
 *
 * <p>Decisions run a page at a time (DecisionService). A rule that needs the database or another system should
 * load what it needs for the whole page in {@link #prepare} rather than once per RTP in {@link #evaluate}; at
 * 7 million RTPs a day, one query per RTP is the bottleneck.
 */
public interface DecisionRule {

    /** Empty means "this rule has no objection". */
    Optional<Rejection> evaluate(DecisionInput rtp);

    /** Called once before the RTPs of a page are evaluated, in order. */
    default void prepare(List<DecisionInput> page) {
    }

    /** An RTP of the current page was accepted: later RTPs of the same page must see it. */
    default void accepted(DecisionInput rtp) {
    }

    /** The page is decided (committed or not): drop anything kept for it. */
    default void pageDone() {
    }
}
