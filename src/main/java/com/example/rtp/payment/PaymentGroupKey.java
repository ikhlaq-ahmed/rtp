package com.example.rtp.payment;

import java.time.LocalDate;

/**
 * Payments sharing this key can go into one PmtInf (plan rule 6). The local instrument is part of the
 * key as well, so SCT Inst (INST) and ordinary SCT are never mixed in one block.
 */
public record PaymentGroupKey(String debtorIban, LocalDate executionDate, String serviceLevel, String localInstrument) {
}
