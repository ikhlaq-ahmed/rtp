package com.example.rtp.reporting;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/**
 * One pain.014 to write: either a group-level status for a whole Document, or transaction-level items.
 *
 * @param group null for a transaction-level report
 */
public record StatusReport(String msgId, Instant createdAt, OriginalDocument document, GroupStatus group,
                           List<Item> items) {

    public StatusReport {
        items = List.copyOf(items);
    }

    /** The pain.013 Document being answered; Orgnl* references come from here. */
    public record OriginalDocument(long id, String msgId, LocalDateTime creDtTm, int nbOfTxs, BigDecimal ctrlSum) {
    }

    public record GroupStatus(String code, String reasonCode, String reasonText) {
    }

    /**
     * @param instrId         ours, sent as AcctSvcrRef
     * @param orgnlPmtInfId   the creditor's; null if it never arrived (reported as NOTPROVIDED)
     * @param orgnlInstrId    the creditor's own InstrId, if it sent one
     * @param orgnlEndToEndId the creditor's, unchanged
     */
    public record Item(String stsId, String instrId, String orgnlPmtInfId, String orgnlInstrId, String orgnlEndToEndId,
                       String code, String reasonCode, String reasonText) {
    }
}
