package com.example.rtp.ingest;

import com.example.rtp.iso.pain013.ActiveOrHistoricCurrencyAndAmount;
import com.example.rtp.iso.pain013.BranchAndFinancialInstitutionIdentification6;
import com.example.rtp.iso.pain013.CashAccount38;
import com.example.rtp.iso.pain013.CreditTransferTransaction35;
import com.example.rtp.iso.pain013.DateAndDateTime2Choice;
import com.example.rtp.iso.pain013.PartyIdentification135;
import com.example.rtp.iso.pain013.PaymentInstruction31;
import com.example.rtp.iso.pain013.PaymentTypeInformation26;
import com.example.rtp.iso.pain013.RemittanceInformation16;
import com.example.rtp.iso.pain013.ServiceLevel8Choice;
import com.example.rtp.shared.Ids;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import javax.xml.datatype.DatatypeConstants;
import javax.xml.datatype.XMLGregorianCalendar;
import org.springframework.batch.infrastructure.item.ItemProcessor;

import static com.example.rtp.shared.Text.clip;

/**
 * Turns a candidate into a row: assigns our InstrId, maps the fields, and marks Validation Failures
 * (a schema error the precheck pinned to this transaction, otherwise the field rules).
 */
class RtpCandidateProcessor implements ItemProcessor<RtpCandidate, NewRtp> {

    private final IngestRuns.Run run;

    RtpCandidateProcessor(IngestRuns.Run run) {
        this.run = run;
    }

    @Override
    public NewRtp process(RtpCandidate c) {
        IngestRuns.DocumentRef doc = run.document(c.docOrdinal());
        PaymentInstruction31 h = c.header();
        CreditTransferTransaction35 tx = c.tx();

        String schemaError = run.txError(c.docOrdinal(), c.docSeq());
        FieldFailure failure = schemaError != null
                ? FieldFailure.schemaInvalid(clip(schemaError, 105))
                : RtpFieldRules.check(tx).map(f -> new FieldFailure(f.reasonCode(), clip(f.text(), 105))).orElse(null);

        ActiveOrHistoricCurrencyAndAmount amount = tx.getAmt() == null ? null : tx.getAmt().getInstdAmt();
        return new NewRtp(
                Ids.instrId(),
                doc.id(),
                c.docSeq(),
                doc.msgId(),
                clip(h.getPmtInfId(), 35),
                clip(tx.getPmtId() == null ? null : tx.getPmtId().getInstrId(), 35),
                clip(tx.getPmtId() == null ? null : tx.getPmtId().getEndToEndId(), 35),
                amount == null ? null : amount.getValue(),
                amount == null ? null : clip(amount.getCcy(), 3),
                clip(iban(h.getDbtrAcct()), 34),
                clip(name(h.getDbtr()), 140),
                clip(iban(tx.getCdtrAcct()), 34),
                clip(name(tx.getCdtr()), 140),
                clip(bic(tx.getCdtrAgt()), 11),
                date(h.getReqdExctnDt()),
                dateTime(h.getXpryDt()),
                clip(serviceLevel(tx.getPmtTpInf(), h.getPmtTpInf()), 35),
                clip(localInstrument(tx.getPmtTpInf(), h.getPmtTpInf()), 35),
                clip(remittanceText(tx.getRmtInf()), 140),
                clip(creditorReference(tx.getRmtInf()), 35),
                failure);
    }

    /** Transaction-level PmtTpInf wins over the PmtInf-level one, field by field. */
    private static String serviceLevel(PaymentTypeInformation26 txLevel, PaymentTypeInformation26 header) {
        String fromTx = serviceLevel(txLevel);
        return fromTx != null ? fromTx : serviceLevel(header);
    }

    private static String serviceLevel(PaymentTypeInformation26 p) {
        if (p == null || p.getSvcLvl().isEmpty()) {
            return null;
        }
        ServiceLevel8Choice s = p.getSvcLvl().getFirst();
        return s.getCd() != null ? s.getCd() : s.getPrtry();
    }

    private static String localInstrument(PaymentTypeInformation26 txLevel, PaymentTypeInformation26 header) {
        String fromTx = localInstrument(txLevel);
        return fromTx != null ? fromTx : localInstrument(header);
    }

    private static String localInstrument(PaymentTypeInformation26 p) {
        if (p == null || p.getLclInstrm() == null) {
            return null;
        }
        return p.getLclInstrm().getCd() != null ? p.getLclInstrm().getCd() : p.getLclInstrm().getPrtry();
    }

    private static String remittanceText(RemittanceInformation16 rmt) {
        return rmt == null || rmt.getUstrd().isEmpty() ? null : rmt.getUstrd().getFirst();
    }

    private static String creditorReference(RemittanceInformation16 rmt) {
        if (rmt == null || rmt.getStrd().isEmpty() || rmt.getStrd().getFirst().getCdtrRefInf() == null) {
            return null;
        }
        return rmt.getStrd().getFirst().getCdtrRefInf().getRef();
    }

    private static String iban(CashAccount38 account) {
        return account == null || account.getId() == null ? null : account.getId().getIBAN();
    }

    private static String name(PartyIdentification135 party) {
        return party == null ? null : party.getNm();
    }

    private static String bic(BranchAndFinancialInstitutionIdentification6 agent) {
        return agent == null || agent.getFinInstnId() == null ? null : agent.getFinInstnId().getBICFI();
    }

    private static LocalDate date(DateAndDateTime2Choice choice) {
        if (choice == null) {
            return null;
        }
        XMLGregorianCalendar c = choice.getDt() != null ? choice.getDt() : choice.getDtTm();
        return c == null ? null : LocalDate.of(c.getYear(), c.getMonth(), c.getDay());
    }

    /** Date-times are stored in UTC; a value without an offset is taken as already UTC. */
    private static LocalDateTime dateTime(DateAndDateTime2Choice choice) {
        if (choice == null) {
            return null;
        }
        if (choice.getDtTm() != null) {
            XMLGregorianCalendar c = choice.getDtTm();
            if (c.getTimezone() == DatatypeConstants.FIELD_UNDEFINED) {
                return LocalDateTime.of(c.getYear(), c.getMonth(), c.getDay(), c.getHour(), c.getMinute(), c.getSecond());
            }
            return c.toGregorianCalendar().toZonedDateTime().withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
        }
        LocalDate d = date(choice);
        return d == null ? null : d.atStartOfDay();
    }
}
