package com.example.rtp.payment;

import com.example.rtp.iso.pain001.AccountIdentification4Choice;
import com.example.rtp.iso.pain001.ActiveOrHistoricCurrencyAndAmount;
import com.example.rtp.iso.pain001.AmountType3Choice;
import com.example.rtp.iso.pain001.BranchAndFinancialInstitutionIdentification4;
import com.example.rtp.iso.pain001.CashAccount16;
import com.example.rtp.iso.pain001.ChargeBearerType1Code;
import com.example.rtp.iso.pain001.CreditTransferTransactionInformation10;
import com.example.rtp.iso.pain001.CreditorReferenceInformation2;
import com.example.rtp.iso.pain001.CreditorReferenceType1Choice;
import com.example.rtp.iso.pain001.CreditorReferenceType2;
import com.example.rtp.iso.pain001.CustomerCreditTransferInitiationV03;
import com.example.rtp.iso.pain001.Document;
import com.example.rtp.iso.pain001.DocumentType3Code;
import com.example.rtp.iso.pain001.FinancialInstitutionIdentification7;
import com.example.rtp.iso.pain001.GroupHeader32;
import com.example.rtp.iso.pain001.LocalInstrument2Choice;
import com.example.rtp.iso.pain001.ObjectFactory;
import com.example.rtp.iso.pain001.PartyIdentification32;
import com.example.rtp.iso.pain001.PaymentIdentification1;
import com.example.rtp.iso.pain001.PaymentInstructionInformation3;
import com.example.rtp.iso.pain001.PaymentMethod3Code;
import com.example.rtp.iso.pain001.PaymentTypeInformation19;
import com.example.rtp.iso.pain001.RemittanceInformation5;
import com.example.rtp.iso.pain001.ServiceLevel8Choice;
import com.example.rtp.iso.pain001.StructuredRemittanceInformation7;
import com.example.rtp.shared.Xsd;
import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.Marshaller;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import javax.xml.datatype.DatatypeConfigurationException;
import javax.xml.datatype.DatatypeFactory;
import javax.xml.datatype.XMLGregorianCalendar;
import javax.xml.validation.Schema;

/**
 * Turns a planned file into pain.001.001.03 XML. Marshalling validates against the XSD, so a file
 * that would be rejected downstream is never produced: it fails here, before anything is committed.
 */
public class Pain001Writer {

    private static final JAXBContext JAXB = context();
    private static final Schema SCHEMA = Xsd.load("/xsd/pain.001.001.03.xsd");
    private static final DatatypeFactory DATATYPES = datatypes();
    private static final ObjectFactory FACTORY = new ObjectFactory();

    private final String initiatingPartyName;
    private final String debtorAgentBic;

    public Pain001Writer(String initiatingPartyName, String debtorAgentBic) {
        this.initiatingPartyName = initiatingPartyName;
        this.debtorAgentBic = debtorAgentBic;
    }

    public static final class InvalidPain001Exception extends RuntimeException {
        InvalidPain001Exception(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public String write(PlannedFile file, Instant creationTime) {
        Document doc = new Document();
        CustomerCreditTransferInitiationV03 initn = new CustomerCreditTransferInitiationV03();
        initn.setGrpHdr(groupHeader(file, creationTime));
        for (PlannedPmtInf p : file.pmtInfs()) {
            initn.getPmtInf().add(pmtInf(p));
        }
        doc.setCstmrCdtTrfInitn(initn);
        try {
            Marshaller m = JAXB.createMarshaller();
            m.setSchema(SCHEMA);
            m.setProperty(Marshaller.JAXB_ENCODING, StandardCharsets.UTF_8.name());
            StringWriter out = new StringWriter();
            m.marshal(FACTORY.createDocument(doc), out);
            return out.toString();
        } catch (JAXBException e) {
            String detail = e.getLinkedException() != null ? e.getLinkedException().getMessage() : e.getMessage();
            throw new InvalidPain001Exception("pain.001 " + file.msgId() + " is not schema-valid: " + detail, e);
        }
    }

    private GroupHeader32 groupHeader(PlannedFile file, Instant creationTime) {
        GroupHeader32 h = new GroupHeader32();
        h.setMsgId(file.msgId());
        h.setCreDtTm(DATATYPES.newXMLGregorianCalendar(
                DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(creationTime.atOffset(ZoneOffset.UTC).toLocalDateTime().withNano(0))));
        h.setNbOfTxs(String.valueOf(file.nbOfTxs()));
        h.setCtrlSum(cents(file.ctrlSum()));
        PartyIdentification32 initgPty = new PartyIdentification32();
        initgPty.setNm(initiatingPartyName);
        h.setInitgPty(initgPty);
        return h;
    }

    private PaymentInstructionInformation3 pmtInf(PlannedPmtInf p) {
        PaymentInstructionInformation3 pi = new PaymentInstructionInformation3();
        pi.setPmtInfId(p.pmtInfId());
        pi.setPmtMtd(PaymentMethod3Code.TRF);
        pi.setNbOfTxs(String.valueOf(p.nbOfTxs()));
        pi.setCtrlSum(cents(p.ctrlSum()));
        pi.setPmtTpInf(paymentType(p.key()));
        pi.setReqdExctnDt(date(p.key().executionDate()));
        PartyIdentification32 dbtr = new PartyIdentification32();
        dbtr.setNm(p.lines().getFirst().debtorName());
        pi.setDbtr(dbtr);
        pi.setDbtrAcct(account(p.key().debtorIban()));
        pi.setDbtrAgt(agent(debtorAgentBic));
        pi.setChrgBr(ChargeBearerType1Code.SLEV);
        for (PaymentLine line : p.lines()) {
            pi.getCdtTrfTxInf().add(transaction(line));
        }
        return pi;
    }

    private static PaymentTypeInformation19 paymentType(PaymentGroupKey key) {
        PaymentTypeInformation19 t = new PaymentTypeInformation19();
        if (key.serviceLevel() != null) {
            ServiceLevel8Choice s = new ServiceLevel8Choice();
            s.setCd(key.serviceLevel());
            t.setSvcLvl(s);
        }
        if (key.localInstrument() != null) {
            LocalInstrument2Choice l = new LocalInstrument2Choice();
            l.setCd(key.localInstrument());
            t.setLclInstrm(l);
        }
        return t;
    }

    private static CreditTransferTransactionInformation10 transaction(PaymentLine line) {
        CreditTransferTransactionInformation10 tx = new CreditTransferTransactionInformation10();
        PaymentIdentification1 id = new PaymentIdentification1();
        id.setInstrId(line.instrId());
        id.setEndToEndId(line.endToEndId());
        tx.setPmtId(id);
        ActiveOrHistoricCurrencyAndAmount amt = new ActiveOrHistoricCurrencyAndAmount();
        amt.setCcy("EUR");
        amt.setValue(cents(line.amount()));
        AmountType3Choice amount = new AmountType3Choice();
        amount.setInstdAmt(amt);
        tx.setAmt(amount);
        if (line.creditorAgentBic() != null) {
            tx.setCdtrAgt(agent(line.creditorAgentBic()));
        }
        PartyIdentification32 cdtr = new PartyIdentification32();
        cdtr.setNm(line.creditorName());
        tx.setCdtr(cdtr);
        tx.setCdtrAcct(account(line.creditorIban()));
        tx.setRmtInf(remittance(line));
        return tx;
    }

    /** Structured creditor reference (SCOR) if the creditor sent one, otherwise the unstructured text. */
    private static RemittanceInformation5 remittance(PaymentLine line) {
        if (line.creditorReference() == null && line.remittanceText() == null) {
            return null;
        }
        RemittanceInformation5 r = new RemittanceInformation5();
        if (line.creditorReference() != null) {
            CreditorReferenceType1Choice code = new CreditorReferenceType1Choice();
            code.setCd(DocumentType3Code.SCOR);
            CreditorReferenceType2 type = new CreditorReferenceType2();
            type.setCdOrPrtry(code);
            CreditorReferenceInformation2 ref = new CreditorReferenceInformation2();
            ref.setTp(type);
            ref.setRef(line.creditorReference());
            StructuredRemittanceInformation7 strd = new StructuredRemittanceInformation7();
            strd.setCdtrRefInf(ref);
            r.getStrd().add(strd);
        } else {
            r.getUstrd().add(line.remittanceText());
        }
        return r;
    }

    private static CashAccount16 account(String iban) {
        AccountIdentification4Choice id = new AccountIdentification4Choice();
        id.setIBAN(iban);
        CashAccount16 a = new CashAccount16();
        a.setId(id);
        return a;
    }

    private static BranchAndFinancialInstitutionIdentification4 agent(String bic) {
        FinancialInstitutionIdentification7 fi = new FinancialInstitutionIdentification7();
        fi.setBIC(bic);
        BranchAndFinancialInstitutionIdentification4 a = new BranchAndFinancialInstitutionIdentification4();
        a.setFinInstnId(fi);
        return a;
    }

    private static XMLGregorianCalendar date(LocalDate d) {
        return DATATYPES.newXMLGregorianCalendar(d.toString());
    }

    /** Amounts are stored with 5 decimals but were validated to whole cents at ingest. */
    private static BigDecimal cents(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.UNNECESSARY);
    }

    private static JAXBContext context() {
        try {
            return JAXBContext.newInstance(Document.class);
        } catch (JAXBException e) {
            throw new IllegalStateException(e);
        }
    }

    private static DatatypeFactory datatypes() {
        try {
            return DatatypeFactory.newInstance();
        } catch (DatatypeConfigurationException e) {
            throw new IllegalStateException(e);
        }
    }
}
