package com.example.rtp.reporting;

import com.example.rtp.iso.pain014.CreditorPaymentActivationRequestStatusReportV07;
import com.example.rtp.iso.pain014.Document;
import com.example.rtp.iso.pain014.GroupHeader87;
import com.example.rtp.iso.pain014.ObjectFactory;
import com.example.rtp.iso.pain014.OrganisationIdentification29;
import com.example.rtp.iso.pain014.OriginalGroupInformation30;
import com.example.rtp.iso.pain014.OriginalPaymentInstruction31;
import com.example.rtp.iso.pain014.Party38Choice;
import com.example.rtp.iso.pain014.PartyIdentification135;
import com.example.rtp.iso.pain014.PaymentTransaction104;
import com.example.rtp.iso.pain014.StatusReason6Choice;
import com.example.rtp.iso.pain014.StatusReasonInformation12;
import com.example.rtp.shared.Text;
import com.example.rtp.shared.Xsd;
import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.Marshaller;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.xml.datatype.DatatypeConfigurationException;
import javax.xml.datatype.DatatypeFactory;
import javax.xml.datatype.XMLGregorianCalendar;
import javax.xml.validation.Schema;

/**
 * Writes a {@link StatusReport} as pain.014.001.07. Marshalling validates against the XSD, so an invalid
 * report fails before its transaction commits. Thread-safe.
 */
public class Pain014Writer {

    /** EPC convention for a reference the original message did not carry. */
    static final String NOT_PROVIDED = "NOTPROVIDED";
    static final String ORIGINAL_MESSAGE_NAME = "pain.013.001.07";

    private static final JAXBContext JAXB = context();
    private static final Schema SCHEMA = Xsd.load("/xsd/pain.014.001.07.xsd");
    private static final DatatypeFactory DATATYPES = datatypes();
    private static final ObjectFactory FACTORY = new ObjectFactory();

    private final String initiatingPartyName;
    private final String initiatingPartyBic;

    public Pain014Writer(String initiatingPartyName, String initiatingPartyBic) {
        this.initiatingPartyName = initiatingPartyName;
        this.initiatingPartyBic = initiatingPartyBic;
    }

    public static final class InvalidPain014Exception extends RuntimeException {
        InvalidPain014Exception(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public String write(StatusReport report) {
        CreditorPaymentActivationRequestStatusReportV07 rpt = new CreditorPaymentActivationRequestStatusReportV07();
        rpt.setGrpHdr(header(report));
        rpt.setOrgnlGrpInfAndSts(original(report));

        Map<String, OriginalPaymentInstruction31> blocks = new LinkedHashMap<>();
        for (StatusReport.Item item : report.items()) {
            String pmtInfId = item.orgnlPmtInfId() == null ? NOT_PROVIDED : item.orgnlPmtInfId();
            blocks.computeIfAbsent(pmtInfId, id -> {
                OriginalPaymentInstruction31 b = new OriginalPaymentInstruction31();
                b.setOrgnlPmtInfId(id);
                return b;
            }).getTxInfAndSts().add(transaction(item));
        }
        rpt.getOrgnlPmtInfAndSts().addAll(blocks.values());

        Document doc = new Document();
        doc.setCdtrPmtActvtnReqStsRpt(rpt);
        try {
            Marshaller m = JAXB.createMarshaller();
            m.setSchema(SCHEMA);
            m.setProperty(Marshaller.JAXB_ENCODING, StandardCharsets.UTF_8.name());
            StringWriter out = new StringWriter();
            m.marshal(FACTORY.createDocument(doc), out);
            return out.toString();
        } catch (JAXBException e) {
            String detail = e.getLinkedException() != null ? e.getLinkedException().getMessage() : e.getMessage();
            throw new InvalidPain014Exception("pain.014 " + report.msgId() + " is not schema-valid: " + detail, e);
        }
    }

    private GroupHeader87 header(StatusReport report) {
        GroupHeader87 h = new GroupHeader87();
        h.setMsgId(report.msgId());
        h.setCreDtTm(dateTime(LocalDateTime.ofInstant(report.createdAt(), ZoneOffset.UTC)));
        PartyIdentification135 initgPty = new PartyIdentification135();
        initgPty.setNm(initiatingPartyName);
        OrganisationIdentification29 org = new OrganisationIdentification29();
        org.setAnyBIC(initiatingPartyBic);
        Party38Choice id = new Party38Choice();
        id.setOrgId(org);
        initgPty.setId(id);
        h.setInitgPty(initgPty);
        return h;
    }

    private static OriginalGroupInformation30 original(StatusReport report) {
        StatusReport.OriginalDocument d = report.document();
        OriginalGroupInformation30 o = new OriginalGroupInformation30();
        o.setOrgnlMsgId(d.msgId());
        o.setOrgnlMsgNmId(ORIGINAL_MESSAGE_NAME);
        o.setOrgnlCreDtTm(dateTime(d.creDtTm()));
        if (report.group() != null) {
            o.setOrgnlNbOfTxs(String.valueOf(d.nbOfTxs()));
            if (d.ctrlSum() != null) {
                o.setOrgnlCtrlSum(money(d.ctrlSum()));
            }
            o.setGrpSts(report.group().code());
            addReason(o.getStsRsnInf(), report.group().reasonCode(), report.group().reasonText());
        }
        return o;
    }

    private static PaymentTransaction104 transaction(StatusReport.Item item) {
        PaymentTransaction104 t = new PaymentTransaction104();
        t.setStsId(item.stsId());
        t.setOrgnlInstrId(item.orgnlInstrId());
        t.setOrgnlEndToEndId(item.orgnlEndToEndId());
        t.setTxSts(item.code());
        addReason(t.getStsRsnInf(), item.reasonCode(), item.reasonText());
        t.setAcctSvcrRef(item.instrId());
        return t;
    }

    private static void addReason(java.util.List<StatusReasonInformation12> target, String code, String text) {
        if (code == null && text == null) {
            return;
        }
        StatusReasonInformation12 r = new StatusReasonInformation12();
        if (code != null) {
            StatusReason6Choice rsn = new StatusReason6Choice();
            rsn.setCd(code);
            r.setRsn(rsn);
        }
        if (text != null) {
            r.getAddtlInf().add(Text.clip(text, 105));
        }
        target.add(r);
    }

    /** Stored with 5 decimals; reported with at least 2 and no trailing zeros beyond. */
    private static BigDecimal money(BigDecimal amount) {
        BigDecimal stripped = amount.stripTrailingZeros();
        return stripped.scale() < 2 ? stripped.setScale(2) : stripped;
    }

    private static XMLGregorianCalendar dateTime(LocalDateTime t) {
        return DATATYPES.newXMLGregorianCalendar(DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(t.withNano(0)));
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
