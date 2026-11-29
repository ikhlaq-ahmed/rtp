package com.example.rtp.reconciliation;

import java.math.BigDecimal;

/**
 * A count of RTPs and their summed amount.
 *
 * @param unknownAmounts RTPs counted whose amount could not be read (possible only for Validation Failures)
 */
public record Tally(int count, BigDecimal amount, int unknownAmounts) {

    public static final Tally ZERO = new Tally(0, BigDecimal.ZERO, 0);

    Tally plus(Tally other) {
        return new Tally(count + other.count, amount.add(other.amount), unknownAmounts + other.unknownAmounts);
    }
}
