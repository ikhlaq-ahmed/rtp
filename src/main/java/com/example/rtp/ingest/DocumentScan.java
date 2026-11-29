package com.example.rtp.ingest;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import org.xml.sax.Attributes;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Sits behind the schema validator for one Document. Collects the GrpHdr fields and the real
 * transaction count and amount sum, and pins each schema error to the transaction it occurred in.
 * Errors outside any CdtTrfTx are document-level and make the whole file fatal.
 */
final class DocumentScan extends DefaultHandler {

    private static final int MAX_DOCUMENT_ERRORS = 20;

    private final int ordinal;
    private final Deque<String> path = new ArrayDeque<>();
    private final StringBuilder text = new StringBuilder();
    private final Map<Integer, String> txErrors = new LinkedHashMap<>();
    private final StringBuilder documentErrors = new StringBuilder();
    private int documentErrorCount;

    private String msgId;
    private String creDtTm;
    private String nbOfTxs;
    private BigDecimal ctrlSum;
    private String initgPtyBic;
    private String initgPtyOtherId;
    private String initgPtyName;

    private int txCount;
    private int currentTx = -1;
    private BigDecimal sum = BigDecimal.ZERO;

    DocumentScan(int ordinal) {
        this.ordinal = ordinal;
    }

    ErrorHandler errorHandler() {
        return new ErrorHandler() {
            @Override
            public void warning(SAXParseException e) {
                // warnings do not invalidate
            }

            @Override
            public void error(SAXParseException e) {
                record(e);
            }

            @Override
            public void fatalError(SAXParseException e) {
                record(e);
            }
        };
    }

    private void record(SAXParseException e) {
        String message = "line " + e.getLineNumber() + ": " + e.getMessage();
        if (currentTx >= 0) {
            txErrors.putIfAbsent(currentTx, message);
        } else if (documentErrorCount++ < MAX_DOCUMENT_ERRORS) {
            documentErrors.append(documentErrors.isEmpty() ? "" : "; ").append(message);
        }
    }

    boolean hasDocumentErrors() {
        return documentErrorCount > 0;
    }

    String documentErrors() {
        return "Document " + ordinal + " is schema-invalid: " + documentErrors;
    }

    DocumentSummary summary() {
        return new DocumentSummary(ordinal, msgId, creDtTm, initgPtyKey(), nbOfTxs, ctrlSum, txCount, sum,
                Map.copyOf(txErrors));
    }

    /** MsgId is unique per sender: identify the sender by BIC, else another id, else its name. */
    private String initgPtyKey() {
        if (initgPtyBic != null) {
            return initgPtyBic;
        }
        if (initgPtyOtherId != null) {
            return initgPtyOtherId;
        }
        return initgPtyName != null ? initgPtyName : "UNKNOWN";
    }

    @Override
    public void startElement(String uri, String localName, String qName, Attributes attributes) {
        path.push(localName);
        text.setLength(0);
        if ("CdtTrfTx".equals(localName) && "PmtInf".equals(parent())) {
            currentTx = txCount++;
        }
    }

    @Override
    public void characters(char[] ch, int start, int length) {
        text.append(ch, start, length);
    }

    @Override
    public void endElement(String uri, String localName, String qName) {
        String value = text.toString().trim();
        String p = pathString();
        switch (p) {
            case "Document/CdtrPmtActvtnReq/GrpHdr/MsgId" -> msgId = value;
            case "Document/CdtrPmtActvtnReq/GrpHdr/CreDtTm" -> creDtTm = value;
            case "Document/CdtrPmtActvtnReq/GrpHdr/NbOfTxs" -> nbOfTxs = value;
            case "Document/CdtrPmtActvtnReq/GrpHdr/CtrlSum" -> ctrlSum = decimal(value);
            case "Document/CdtrPmtActvtnReq/GrpHdr/InitgPty/Nm" -> initgPtyName = value;
            case "Document/CdtrPmtActvtnReq/GrpHdr/InitgPty/Id/OrgId/AnyBIC" -> initgPtyBic = value;
            case "Document/CdtrPmtActvtnReq/GrpHdr/InitgPty/Id/OrgId/Othr/Id",
                 "Document/CdtrPmtActvtnReq/GrpHdr/InitgPty/Id/PrvtId/Othr/Id" -> {
                if (initgPtyOtherId == null) {
                    initgPtyOtherId = value;
                }
            }
            case "Document/CdtrPmtActvtnReq/PmtInf/CdtTrfTx/Amt/InstdAmt" -> {
                BigDecimal amount = decimal(value);
                if (amount != null) {
                    sum = sum.add(amount);
                }
            }
            default -> {
                // not needed for the precheck
            }
        }
        if ("CdtTrfTx".equals(localName) && "PmtInf".equals(parent())) {
            currentTx = -1;
        }
        path.pop();
        text.setLength(0);
    }

    private String parent() {
        // path has the current element on top; the parent is the next one down
        var it = path.iterator();
        it.next();
        return it.hasNext() ? it.next() : null;
    }

    private String pathString() {
        StringBuilder sb = new StringBuilder();
        var it = path.descendingIterator();
        while (it.hasNext()) {
            sb.append(sb.isEmpty() ? "" : "/").append(it.next());
        }
        return sb.toString();
    }

    private static BigDecimal decimal(String s) {
        try {
            return s.isEmpty() ? null : new BigDecimal(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
