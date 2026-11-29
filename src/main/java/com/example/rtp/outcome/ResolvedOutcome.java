package com.example.rtp.outcome;

/**
 * What one pain.002 says about one Payment, after inheritance.
 *
 * @param payment         the matched Payment, or null when the entry matches nothing we sent
 * @param level           the level the status came from (for an unmatched entry, the level of the entry)
 * @param orgnlPmtInfId   as reported (or, for an inherited status, the PmtInf we sent the Payment in)
 * @param orgnlInstrId    as reported in TxInfAndSts, null when inherited
 * @param orgnlEndToEndId as reported in TxInfAndSts, null when inherited
 * @param stsId           TxInfAndSts/StsId, if any
 * @param status          the effective status; {@link StatusInfo#NONE} when no level carried one
 */
public record ResolvedOutcome(PaymentRef payment, Level level, String orgnlPmtInfId, String orgnlInstrId,
                              String orgnlEndToEndId, String stsId, StatusInfo status) {

    public enum Level { GROUP, PMT_INF, TX }

    public boolean matched() {
        return payment != null;
    }
}
