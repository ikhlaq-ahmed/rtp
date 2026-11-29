package com.example.rtp.ingest;

import com.example.rtp.iso.pain013.ActiveOrHistoricCurrencyAndAmount;
import com.example.rtp.iso.pain013.CreditTransferTransaction35;
import java.math.BigDecimal;
import java.util.Optional;

/**
 * Field rules that make an RTP a Validation Failure (it is malformed, so no Decision is made).
 * Business checks such as "the debtor account exists" are Decision rules (Phase 3), not these.
 */
public final class RtpFieldRules {

    /** pain.014 reason AM03: currency not allowed. */
    static final String NOT_ALLOWED_CURRENCY = "AM03";
    /** pain.014 reason AM12: invalid amount. */
    static final String INVALID_AMOUNT = "AM12";

    private RtpFieldRules() {
    }

    public static Optional<FieldFailure> check(CreditTransferTransaction35 tx) {
        if (tx.getAmt() == null) {
            return fail(INVALID_AMOUNT, "Amount missing");
        }
        if (tx.getAmt().getEqvtAmt() != null) {
            return fail(NOT_ALLOWED_CURRENCY, "Equivalent amount not allowed; SRTP requires InstdAmt in EUR");
        }
        ActiveOrHistoricCurrencyAndAmount instd = tx.getAmt().getInstdAmt();
        if (instd == null || instd.getValue() == null) {
            return fail(INVALID_AMOUNT, "Instructed amount missing");
        }
        if (!"EUR".equals(instd.getCcy())) {
            return fail(NOT_ALLOWED_CURRENCY, "Currency " + instd.getCcy() + " not allowed; EUR only");
        }
        BigDecimal amount = instd.getValue();
        if (amount.signum() <= 0) {
            return fail(INVALID_AMOUNT, "Amount must be positive, got " + amount.toPlainString());
        }
        if (amount.stripTrailingZeros().scale() > 2) {
            return fail(INVALID_AMOUNT, "EUR amount has more than 2 decimals: " + amount.toPlainString());
        }
        return Optional.empty();
    }

    private static Optional<FieldFailure> fail(String code, String text) {
        return Optional.of(new FieldFailure(code, text));
    }
}
