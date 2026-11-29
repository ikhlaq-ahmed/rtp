package com.example.rtp.ingest;

/** Why a Document's GrpHdr totals were rejected: AM18 (NbOfTxs) or AM10 (CtrlSum). */
public record ControlTotalsMismatch(String reasonCode, String text) {
}
