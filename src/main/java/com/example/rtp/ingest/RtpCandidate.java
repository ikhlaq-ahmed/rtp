package com.example.rtp.ingest;

import com.example.rtp.iso.pain013.CreditTransferTransaction35;
import com.example.rtp.iso.pain013.PaymentInstruction31;

/**
 * One CdtTrfTx as read from the file, with the header of its PmtInf (whose own CdtTrfTx list stays empty).
 * {@code docOrdinal} is the Document's position in the file, {@code docSeq} the transaction's position in the Document.
 */
public record RtpCandidate(int docOrdinal, int docSeq, PaymentInstruction31 header, CreditTransferTransaction35 tx) {
}
