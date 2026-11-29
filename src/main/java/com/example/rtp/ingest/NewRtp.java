package com.example.rtp.ingest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** A row ready to insert into {@code rtp}; {@code failure} set means it is a Validation Failure. */
record NewRtp(
        String instrId,
        long documentId,
        int docSeq,
        String sourceMsgId,
        String orgnlPmtInfId,
        String orgnlInstrId,
        String endToEndId,
        BigDecimal amount,
        String currency,
        String debtorIban,
        String debtorName,
        String creditorIban,
        String creditorName,
        String creditorAgentBic,
        LocalDate reqdExctnDt,
        LocalDateTime xpryDtTm,
        String serviceLevel,
        String localInstrument,
        String remittanceText,
        String creditorReference,
        FieldFailure failure) {
}
