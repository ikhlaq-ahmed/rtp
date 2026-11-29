package com.example.rtp.outcome;

import java.util.Map;

/**
 * What {@link OutcomeService#receive} did with one message.
 *
 * @param msgId       the pain.002 GrpHdr/MsgId, null if it could not be read
 * @param disposition how the message as a whole was handled
 * @param items       per-Payment results; empty unless PROCESSED
 */
public record Pain002Receipt(String msgId, Disposition disposition, Map<OutcomeResult, Integer> items) {

    public enum Disposition {
        /** Applied; see items. */
        PROCESSED,
        /** Seen this MsgId before; nothing done (plan rule 2). */
        DUPLICATE,
        /** OrgnlMsgId is not a pain.001 we sent; exception case opened. */
        UNMATCHED,
        /** Valid, but could not be applied; stored as FAILED with an exception case. */
        FAILED,
        /** Not a schema-valid pain.002; exception case opened. */
        INVALID
    }

    public Pain002Receipt {
        items = Map.copyOf(items);
    }

    static Pain002Receipt of(String msgId, Disposition disposition) {
        return new Pain002Receipt(msgId, disposition, Map.of());
    }

    public int count(OutcomeResult result) {
        return items.getOrDefault(result, 0);
    }
}
