package com.example.rtp.ingest;

import com.example.rtp.iso.pain013.BranchAndFinancialInstitutionIdentification6;
import com.example.rtp.iso.pain013.CashAccount38;
import com.example.rtp.iso.pain013.ChargeBearerType1Code;
import com.example.rtp.iso.pain013.CreditTransferTransaction35;
import com.example.rtp.iso.pain013.DateAndDateTime2Choice;
import com.example.rtp.iso.pain013.PartyIdentification135;
import com.example.rtp.iso.pain013.PaymentCondition1;
import com.example.rtp.iso.pain013.PaymentInstruction31;
import com.example.rtp.iso.pain013.PaymentMethod7Code;
import com.example.rtp.iso.pain013.PaymentTypeInformation26;
import com.example.rtp.shared.SecureXml;
import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.Unmarshaller;
import jakarta.xml.bind.ValidationEvent;
import java.io.BufferedInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.springframework.batch.infrastructure.item.support.AbstractItemCountingItemStreamItemReader;

/**
 * Second pass: streams one {@link RtpCandidate} per CdtTrfTx using StAX plus JAXB fragment
 * unmarshalling (plan rule 3). The PmtInf header fields come before its transactions in the XSD,
 * so each header is unmarshalled once and shared by its transactions. Memory use is one transaction.
 *
 * <p>Restartable: Spring Batch saves the read count with each committed chunk, and on restart
 * the reader skips that many transactions.
 */
public class Pain013Reader extends AbstractItemCountingItemStreamItemReader<RtpCandidate> {

    private static final JAXBContext JAXB = createContext();

    private final Path file;
    private InputStream in;
    private XMLStreamReader r;
    private Unmarshaller unmarshaller;

    private int depth;
    private int docOrdinal = -1;
    private int docSeq;
    private int pmtInfDepth = -1;
    private PaymentInstruction31 header;

    public Pain013Reader(Path file) {
        this.file = file;
        setName("pain013Reader");
    }

    @Override
    protected void doOpen() throws Exception {
        in = new BufferedInputStream(Files.newInputStream(file));
        r = SecureXml.inputFactory().createXMLStreamReader(in);
        unmarshaller = JAXB.createUnmarshaller();
        // The precheck already validated against the XSD; here we keep going and let field rules decide.
        unmarshaller.setEventHandler(event -> event.getSeverity() != ValidationEvent.FATAL_ERROR);
    }

    @Override
    protected RtpCandidate doRead() throws Exception {
        while (true) {
            switch (r.getEventType()) {
                case XMLStreamConstants.START_ELEMENT -> {
                    String name = r.getLocalName();
                    if (pmtInfDepth >= 0 && depth == pmtInfDepth + 1) {
                        if ("CdtTrfTx".equals(name)) {
                            CreditTransferTransaction35 tx = unmarshal(CreditTransferTransaction35.class);
                            return new RtpCandidate(docOrdinal, docSeq++, header, tx);
                        }
                        readHeaderField(name);
                        continue; // unmarshal/readText already advanced the reader
                    }
                    if (Pain013Precheck.isPain013Document(r)) {
                        docOrdinal++;
                        docSeq = 0;
                    } else if ("PmtInf".equals(name) && Pain013Schema.NAMESPACE.equals(r.getNamespaceURI())) {
                        pmtInfDepth = depth;
                        header = new PaymentInstruction31();
                    }
                    depth++;
                }
                case XMLStreamConstants.END_ELEMENT -> {
                    depth--;
                    if (depth == pmtInfDepth && "PmtInf".equals(r.getLocalName())) {
                        pmtInfDepth = -1;
                        header = null;
                    }
                }
                case XMLStreamConstants.END_DOCUMENT -> {
                    return null;
                }
                default -> {
                    // text, comments: nothing to do
                }
            }
            r.next();
        }
    }

    private void readHeaderField(String name) throws JAXBException, XMLStreamException {
        switch (name) {
            case "PmtInfId" -> header.setPmtInfId(readText());
            case "PmtMtd" -> header.setPmtMtd(PaymentMethod7Code.fromValue(readText()));
            case "PmtTpInf" -> header.setPmtTpInf(unmarshal(PaymentTypeInformation26.class));
            case "ReqdExctnDt" -> header.setReqdExctnDt(unmarshal(DateAndDateTime2Choice.class));
            case "XpryDt" -> header.setXpryDt(unmarshal(DateAndDateTime2Choice.class));
            case "PmtCond" -> header.setPmtCond(unmarshal(PaymentCondition1.class));
            case "Dbtr" -> header.setDbtr(unmarshal(PartyIdentification135.class));
            case "DbtrAcct" -> header.setDbtrAcct(unmarshal(CashAccount38.class));
            case "DbtrAgt" -> header.setDbtrAgt(unmarshal(BranchAndFinancialInstitutionIdentification6.class));
            case "UltmtDbtr" -> header.setUltmtDbtr(unmarshal(PartyIdentification135.class));
            case "ChrgBr" -> header.setChrgBr(ChargeBearerType1Code.fromValue(readText()));
            default -> skipElement(); // not in the XSD; the precheck would have rejected it
        }
    }

    /** Skips the current element's subtree; leaves the reader on the event after its END_ELEMENT. */
    private void skipElement() throws XMLStreamException {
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

    /** Reads simple element text and leaves the reader on the event after its END_ELEMENT. */
    private String readText() throws XMLStreamException {
        String text = r.getElementText().trim();
        r.next();
        return text;
    }

    /** Unmarshals the current element; JAXB leaves the reader on the event after its END_ELEMENT. */
    private <T> T unmarshal(Class<T> type) throws JAXBException {
        return unmarshaller.unmarshal(r, type).getValue();
    }

    @Override
    protected void doClose() throws Exception {
        if (r != null) {
            r.close();
        }
        if (in != null) {
            in.close();
        }
    }

    private static JAXBContext createContext() {
        try {
            return JAXBContext.newInstance(PaymentInstruction31.class.getPackageName());
        } catch (JAXBException e) {
            throw new IllegalStateException(e);
        }
    }
}
