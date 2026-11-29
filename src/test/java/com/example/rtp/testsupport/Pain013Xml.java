package com.example.rtp.testsupport;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds schema-valid pain.013.001.07 Documents (and multi-Document files) for tests.
 * Overrides let a test break exactly one thing: a control total, a currency, a field.
 */
public final class Pain013Xml {

    public static final String NS = "urn:iso:std:iso:20022:tech:xsd:pain.013.001.07";

    private final String msgId;
    private String initgPtyBic = "CRDTFRPPXXX";
    private String nbOfTxsOverride;
    private String ctrlSumOverride;
    private boolean omitCtrlSum;
    private String grpHdrExtra = "";
    private final List<PmtInf> pmtInfs = new ArrayList<>();

    private Pain013Xml(String msgId) {
        this.msgId = msgId;
    }

    public static Pain013Xml document(String msgId) {
        return new Pain013Xml(msgId);
    }

    /** Wraps several Documents in a neutral envelope, the "many Documents per file" layout. */
    public static String file(Pain013Xml... documents) {
        StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Documents>\n");
        for (Pain013Xml d : documents) {
            sb.append(d.documentElement()).append('\n');
        }
        return sb.append("</Documents>\n").toString();
    }

    public Pain013Xml initgPtyBic(String bic) {
        this.initgPtyBic = bic;
        return this;
    }

    public Pain013Xml nbOfTxs(String value) {
        this.nbOfTxsOverride = value;
        return this;
    }

    public Pain013Xml ctrlSum(String value) {
        this.ctrlSumOverride = value;
        return this;
    }

    public Pain013Xml withoutCtrlSum() {
        this.omitCtrlSum = true;
        return this;
    }

    /** Inserts raw XML at the end of GrpHdr, e.g. to make the header schema-invalid. */
    public Pain013Xml grpHdrExtra(String xml) {
        this.grpHdrExtra = xml;
        return this;
    }

    public PmtInf pmtInf(String pmtInfId) {
        PmtInf p = new PmtInf(this, pmtInfId);
        pmtInfs.add(p);
        return p;
    }

    /** Adds one PmtInf with {@code count} valid 10.00 EUR transactions, EndToEndIds unique per Document. */
    public Pain013Xml withTransactions(int count) {
        PmtInf p = pmtInf("PMTINF-" + msgId);
        for (int i = 1; i <= count; i++) {
            p.tx(clip35(msgId + "-" + i), "10.00");
        }
        return this;
    }

    private static String clip35(String s) {
        return s.length() <= 35 ? s : s.substring(s.length() - 35);
    }

    public String xml() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" + documentElement();
    }

    String documentElement() {
        List<Tx> all = pmtInfs.stream().flatMap(p -> p.txs.stream()).toList();
        BigDecimal sum = all.stream().map(t -> new BigDecimal(t.amount)).reduce(BigDecimal.ZERO, BigDecimal::add);
        String nbOfTxs = nbOfTxsOverride != null ? nbOfTxsOverride : String.valueOf(all.size());
        String ctrlSum = ctrlSumOverride != null ? ctrlSumOverride : sum.toPlainString();

        StringBuilder sb = new StringBuilder();
        sb.append("<Document xmlns=\"").append(NS).append("\"><CdtrPmtActvtnReq><GrpHdr>")
                .append("<MsgId>").append(msgId).append("</MsgId>")
                .append("<CreDtTm>2026-11-28T09:00:00</CreDtTm>")
                .append("<NbOfTxs>").append(nbOfTxs).append("</NbOfTxs>");
        if (!omitCtrlSum) {
            sb.append("<CtrlSum>").append(ctrlSum).append("</CtrlSum>");
        }
        sb.append("<InitgPty><Nm>Creditor Ltd</Nm><Id><OrgId><AnyBIC>").append(initgPtyBic)
                .append("</AnyBIC></OrgId></Id></InitgPty>")
                .append(grpHdrExtra)
                .append("</GrpHdr>");
        for (PmtInf p : pmtInfs) {
            p.appendTo(sb);
        }
        return sb.append("</CdtrPmtActvtnReq></Document>").toString();
    }

    public static final class PmtInf {
        private final Pain013Xml owner;
        private final String pmtInfId;
        private String debtorIban = "DE89370400440532013000";
        private String reqdExctnDt = "2026-11-30";
        private final List<Tx> txs = new ArrayList<>();
        private String paymentTypeXml = "";

        private PmtInf(Pain013Xml owner, String pmtInfId) {
            this.owner = owner;
            this.pmtInfId = pmtInfId;
        }

        public PmtInf debtorIban(String iban) {
            this.debtorIban = iban;
            return this;
        }

        public PmtInf reqdExctnDt(String date) {
            this.reqdExctnDt = date;
            return this;
        }

        /** PmtInf-level PmtTpInf; {@code localInstrument} may be null. */
        public PmtInf paymentType(String serviceLevel, String localInstrument) {
            this.paymentTypeXml = "<PmtTpInf><SvcLvl><Cd>" + serviceLevel + "</Cd></SvcLvl>"
                    + (localInstrument == null ? "" : "<LclInstrm><Cd>" + localInstrument + "</Cd></LclInstrm>")
                    + "</PmtTpInf>";
            return this;
        }

        public PmtInf tx(String endToEndId, String amount) {
            return tx(Tx.of(endToEndId, amount));
        }

        public PmtInf tx(Tx tx) {
            txs.add(tx);
            return this;
        }

        public Pain013Xml done() {
            return owner;
        }

        private void appendTo(StringBuilder sb) {
            sb.append("<PmtInf><PmtInfId>").append(pmtInfId).append("</PmtInfId>")
                    .append("<PmtMtd>TRF</PmtMtd>")
                    .append(paymentTypeXml)
                    .append("<ReqdExctnDt><Dt>").append(reqdExctnDt).append("</Dt></ReqdExctnDt>")
                    .append("<XpryDt><DtTm>2026-12-01T00:00:00</DtTm></XpryDt>")
                    .append("<Dbtr><Nm>Debtor Name</Nm></Dbtr>")
                    .append("<DbtrAcct><Id><IBAN>").append(debtorIban).append("</IBAN></Id></DbtrAcct>")
                    .append("<DbtrAgt><FinInstnId><BICFI>COBADEFFXXX</BICFI></FinInstnId></DbtrAgt>");
            for (Tx t : txs) {
                t.appendTo(sb);
            }
            sb.append("</PmtInf>");
        }
    }

    /**
     * One CdtTrfTx. {@code rawPmtId} replaces the whole PmtId element when set, to produce schema errors.
     */
    public record Tx(String creditorInstrId, String endToEndId, String amount, String currency, String rawPmtId,
                     String rmtInfXml) {

        public static Tx of(String endToEndId, String amount) {
            return new Tx(null, endToEndId, amount, "EUR", null, null);
        }

        public Tx withCreditorInstrId(String id) {
            return new Tx(id, endToEndId, amount, currency, rawPmtId, rmtInfXml);
        }

        public Tx inCurrency(String ccy) {
            return new Tx(creditorInstrId, endToEndId, amount, ccy, rawPmtId, rmtInfXml);
        }

        public Tx withRawPmtId(String xml) {
            return new Tx(creditorInstrId, endToEndId, amount, currency, xml, rmtInfXml);
        }

        public Tx withRemittanceText(String text) {
            return new Tx(creditorInstrId, endToEndId, amount, currency, rawPmtId, "<RmtInf><Ustrd>" + text + "</Ustrd></RmtInf>");
        }

        public Tx withCreditorReference(String ref) {
            return new Tx(creditorInstrId, endToEndId, amount, currency, rawPmtId,
                    "<RmtInf><Strd><CdtrRefInf><Ref>" + ref + "</Ref></CdtrRefInf></Strd></RmtInf>");
        }

        private void appendTo(StringBuilder sb) {
            sb.append("<CdtTrfTx>");
            if (rawPmtId != null) {
                sb.append(rawPmtId);
            } else {
                sb.append("<PmtId>");
                if (creditorInstrId != null) {
                    sb.append("<InstrId>").append(creditorInstrId).append("</InstrId>");
                }
                sb.append("<EndToEndId>").append(endToEndId).append("</EndToEndId></PmtId>");
            }
            sb.append("<Amt><InstdAmt Ccy=\"").append(currency).append("\">").append(amount).append("</InstdAmt></Amt>")
                    .append("<ChrgBr>SLEV</ChrgBr>")
                    .append("<CdtrAgt><FinInstnId><BICFI>BNPAFRPPXXX</BICFI></FinInstnId></CdtrAgt>")
                    .append("<Cdtr><Nm>Creditor Ltd</Nm></Cdtr>")
                    .append("<CdtrAcct><Id><IBAN>FR1420041010050500013M02606</IBAN></Id></CdtrAcct>")
                    .append(rmtInfXml == null ? "" : rmtInfXml)
                    .append("</CdtTrfTx>");
        }
    }
}
