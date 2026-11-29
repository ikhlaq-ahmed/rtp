package com.example.rtp.outcome;

/**
 * One level's status in a pain.002 (GrpSts, PmtInfSts or TxSts) with the first StsRsnInf.
 *
 * @param code       the ISO status code, null when the level carries none
 * @param reasonCode StsRsnInf/Rsn/Cd, passed through unchanged
 * @param reasonText StsRsnInf/AddtlInf (and Rsn/Prtry, if used), at most 105 characters
 */
public record StatusInfo(String code, String reasonCode, String reasonText) {

    public static final StatusInfo NONE = new StatusInfo(null, null, null);

    public boolean present() {
        return code != null;
    }

    /** PART means "see the level below", so it never passes down. */
    boolean partial() {
        return "PART".equals(code);
    }
}
