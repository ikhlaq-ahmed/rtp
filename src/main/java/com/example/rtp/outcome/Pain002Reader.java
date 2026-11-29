package com.example.rtp.outcome;

import com.example.rtp.iso.pain002.GroupHeader36;
import com.example.rtp.iso.pain002.OriginalGroupInformation20;
import com.example.rtp.iso.pain002.PaymentTransactionInformation25;
import com.example.rtp.iso.pain002.StatusReasonInformation8;
import com.example.rtp.shared.SecureXml;
import com.example.rtp.shared.Text;
import com.example.rtp.shared.Xsd;
import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.Unmarshaller;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.transform.stax.StAXSource;
import javax.xml.validation.Schema;

/**
 * Reads a pain.002.001.03 into a {@link Pain002Report}. Two streaming passes over the message (plan rule 3):
 * XSD validation first, then StAX with JAXB used only for fragments (GrpHdr, OrgnlGrpInfAndSts, one StsRsnInf
 * or TxInfAndSts at a time). No DTDs, no external entities. Thread-safe.
 */
public class Pain002Reader {

    public static final String NAMESPACE = "urn:iso:std:iso:20022:tech:xsd:pain.002.001.03";

    private static final Schema SCHEMA = Xsd.load("/xsd/pain.002.001.03.xsd");
    private static final JAXBContext JAXB = context();

    public Pain002Report read(String xml) {
        try {
            SCHEMA.newValidator().validate(new StAXSource(open(xml)));
        } catch (Exception e) {
            throw new InvalidPain002Exception(bestEffortMsgId(xml), "Not a valid pain.002.001.03: " + e.getMessage(), e);
        }
        try {
            return parse(open(xml));
        } catch (XMLStreamException | JAXBException | RuntimeException e) {
            throw new InvalidPain002Exception(bestEffortMsgId(xml), "Unreadable pain.002: " + e.getMessage(), e);
        }
    }

    private static XMLStreamReader open(String xml) throws XMLStreamException {
        XMLInputFactory f = SecureXml.inputFactory();
        return f.createFilteredReader(f.createXMLStreamReader(new StringReader(xml)), r -> {
            if (r.getEventType() == XMLStreamConstants.DTD) {
                throw new IllegalArgumentException("DOCTYPE is not allowed");
            }
            return true;
        });
    }

    private Pain002Report parse(XMLStreamReader r) throws XMLStreamException, JAXBException {
        Unmarshaller u = JAXB.createUnmarshaller();
        String msgId = null;
        OriginalGroupInformation20 group = null;
        List<PmtInfReport> pmtInfs = new ArrayList<>();
        while (r.getEventType() != XMLStreamConstants.END_DOCUMENT) {
            if (r.getEventType() == XMLStreamConstants.START_ELEMENT) {
                switch (r.getLocalName()) {
                    case "GrpHdr" -> {
                        msgId = u.unmarshal(r, GroupHeader36.class).getValue().getMsgId();
                        continue;
                    }
                    case "OrgnlGrpInfAndSts" -> {
                        group = u.unmarshal(r, OriginalGroupInformation20.class).getValue();
                        continue;
                    }
                    case "OrgnlPmtInfAndSts" -> {
                        pmtInfs.add(readPmtInf(r, u));
                        continue;
                    }
                    default -> {
                        // Document, CstmrPmtStsRpt: descend
                    }
                }
            }
            r.next();
        }
        String grpSts = group.getGrpSts() == null ? null : group.getGrpSts().value();
        return new Pain002Report(msgId, group.getOrgnlMsgId(), group.getOrgnlMsgNmId(),
                status(grpSts, group.getStsRsnInf()), pmtInfs);
    }

    /** Reads one OrgnlPmtInfAndSts; its header fields come before its TxInfAndSts in the XSD. */
    private static PmtInfReport readPmtInf(XMLStreamReader r, Unmarshaller u) throws XMLStreamException, JAXBException {
        String id = null;
        String sts = null;
        List<StatusReasonInformation8> reasons = new ArrayList<>();
        List<TxReport> txs = new ArrayList<>();
        r.next();
        while (r.getEventType() != XMLStreamConstants.END_ELEMENT) {
            if (r.getEventType() != XMLStreamConstants.START_ELEMENT) {
                r.next();
                continue;
            }
            switch (r.getLocalName()) {
                case "OrgnlPmtInfId" -> id = readText(r);
                case "PmtInfSts" -> sts = readText(r);
                case "StsRsnInf" -> reasons.add(u.unmarshal(r, StatusReasonInformation8.class).getValue());
                case "TxInfAndSts" -> txs.add(tx(u.unmarshal(r, PaymentTransactionInformation25.class).getValue()));
                default -> skipElement(r); // OrgnlNbOfTxs, OrgnlCtrlSum, NbOfTxsPerSts
            }
        }
        r.next(); // past </OrgnlPmtInfAndSts>
        return new PmtInfReport(id, status(sts, reasons), txs);
    }

    private static TxReport tx(PaymentTransactionInformation25 t) {
        String code = t.getTxSts() == null ? null : t.getTxSts().value();
        return new TxReport(t.getStsId(), t.getOrgnlInstrId(), t.getOrgnlEndToEndId(), status(code, t.getStsRsnInf()));
    }

    /** The status of one level with its first reason. Rsn/Prtry is not an ISO code, so it goes into the text. */
    static StatusInfo status(String code, List<StatusReasonInformation8> reasons) {
        if (reasons.isEmpty()) {
            return code == null ? StatusInfo.NONE : new StatusInfo(code, null, null);
        }
        StatusReasonInformation8 first = reasons.getFirst();
        String cd = first.getRsn() == null ? null : first.getRsn().getCd();
        String prtry = first.getRsn() == null ? null : first.getRsn().getPrtry();
        String addtl = String.join(" ", first.getAddtlInf());
        String text;
        if (prtry != null) {
            text = addtl.isEmpty() ? prtry : prtry + ": " + addtl;
        } else {
            text = addtl.isEmpty() ? null : addtl;
        }
        return new StatusInfo(code, cd, Text.clip(text, 105));
    }

    private static String readText(XMLStreamReader r) throws XMLStreamException {
        String text = r.getElementText().trim();
        r.next();
        return text;
    }

    /** Skips the current element's subtree; leaves the reader on the event after its END_ELEMENT. */
    private static void skipElement(XMLStreamReader r) throws XMLStreamException {
        int nested = 0;
        while (true) {
            int event = r.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                nested++;
            } else if (event == XMLStreamConstants.END_ELEMENT && nested-- == 0) {
                r.next();
                return;
            }
        }
    }

    /** For the exception case of an invalid message: GrpHdr/MsgId if the XML is readable that far. */
    private static String bestEffortMsgId(String xml) {
        try {
            XMLStreamReader r = open(xml);
            boolean inGrpHdr = false;
            while (r.hasNext()) {
                if (r.next() == XMLStreamConstants.START_ELEMENT) {
                    if ("GrpHdr".equals(r.getLocalName())) {
                        inGrpHdr = true;
                    } else if (inGrpHdr && "MsgId".equals(r.getLocalName())) {
                        return Text.clip(r.getElementText().trim(), 35);
                    }
                }
            }
        } catch (Exception e) {
            // unreadable: no MsgId to report
        }
        return null;
    }

    private static JAXBContext context() {
        try {
            return JAXBContext.newInstance(GroupHeader36.class.getPackageName());
        } catch (JAXBException e) {
            throw new IllegalStateException(e);
        }
    }
}
