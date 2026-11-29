package com.example.rtp.testsupport;

import java.util.ArrayList;
import java.util.List;

/** Builds schema-valid pain.002.001.03 messages, the way the Payment App would send them. */
public final class Pain002Xml {

    public static final String NS = "urn:iso:std:iso:20022:tech:xsd:pain.002.001.03";

    private final String msgId;
    private final String orgnlMsgId;
    private String orgnlMsgNmId = "pain.001.001.03";
    private String grpSts;
    private String grpReason;
    private final List<PmtInf> pmtInfs = new ArrayList<>();

    private Pain002Xml(String msgId, String orgnlMsgId) {
        this.msgId = msgId;
        this.orgnlMsgId = orgnlMsgId;
    }

    public static Pain002Xml report(String msgId, String orgnlPain001MsgId) {
        return new Pain002Xml(msgId, orgnlPain001MsgId);
    }

    public Pain002Xml orgnlMsgNmId(String value) {
        this.orgnlMsgNmId = value;
        return this;
    }

    public Pain002Xml groupStatus(String code) {
        return groupStatus(code, null);
    }

    public Pain002Xml groupStatus(String code, String reasonCode) {
        this.grpSts = code;
        this.grpReason = reasonCode;
        return this;
    }

    public PmtInf pmtInf(String orgnlPmtInfId) {
        PmtInf p = new PmtInf(this, orgnlPmtInfId);
        pmtInfs.add(p);
        return p;
    }

    public String xml() {
        StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<Document xmlns=\"").append(NS).append("\"><CstmrPmtStsRpt>")
                .append("<GrpHdr><MsgId>").append(msgId).append("</MsgId>")
                .append("<CreDtTm>2026-11-28T10:00:00</CreDtTm></GrpHdr>")
                .append("<OrgnlGrpInfAndSts><OrgnlMsgId>").append(orgnlMsgId).append("</OrgnlMsgId>")
                .append("<OrgnlMsgNmId>").append(orgnlMsgNmId).append("</OrgnlMsgNmId>");
        if (grpSts != null) {
            sb.append("<GrpSts>").append(grpSts).append("</GrpSts>");
        }
        reason(sb, grpReason, null);
        sb.append("</OrgnlGrpInfAndSts>");
        for (PmtInf p : pmtInfs) {
            p.appendTo(sb);
        }
        return sb.append("</CstmrPmtStsRpt></Document>").toString();
    }

    private static void reason(StringBuilder sb, String code, String text) {
        if (code == null && text == null) {
            return;
        }
        sb.append("<StsRsnInf>");
        if (code != null) {
            sb.append("<Rsn><Cd>").append(code).append("</Cd></Rsn>");
        }
        if (text != null) {
            sb.append("<AddtlInf>").append(text).append("</AddtlInf>");
        }
        sb.append("</StsRsnInf>");
    }

    public static final class PmtInf {
        private final Pain002Xml owner;
        private final String orgnlPmtInfId;
        private String sts;
        private String reason;
        private final List<Tx> txs = new ArrayList<>();

        private PmtInf(Pain002Xml owner, String orgnlPmtInfId) {
            this.owner = owner;
            this.orgnlPmtInfId = orgnlPmtInfId;
        }

        public PmtInf status(String code) {
            return status(code, null);
        }

        public PmtInf status(String code, String reasonCode) {
            this.sts = code;
            this.reason = reasonCode;
            return this;
        }

        /** A TxInfAndSts that echoes our InstrId. */
        public PmtInf tx(String instrId, String code) {
            return tx(new Tx(null, instrId, null, code, null, null));
        }

        public PmtInf tx(String instrId, String code, String reasonCode) {
            return tx(new Tx(null, instrId, null, code, reasonCode, null));
        }

        public PmtInf tx(Tx tx) {
            txs.add(tx);
            return this;
        }

        public Pain002Xml done() {
            return owner;
        }

        private void appendTo(StringBuilder sb) {
            sb.append("<OrgnlPmtInfAndSts><OrgnlPmtInfId>").append(orgnlPmtInfId).append("</OrgnlPmtInfId>");
            if (sts != null) {
                sb.append("<PmtInfSts>").append(sts).append("</PmtInfSts>");
            }
            reason(sb, reason, null);
            for (Tx t : txs) {
                t.appendTo(sb);
            }
            sb.append("</OrgnlPmtInfAndSts>");
        }
    }

    /** One TxInfAndSts; every field may be null. */
    public record Tx(String stsId, String orgnlInstrId, String orgnlEndToEndId, String code, String reasonCode,
                     String reasonText) {

        private void appendTo(StringBuilder sb) {
            sb.append("<TxInfAndSts>");
            if (stsId != null) {
                sb.append("<StsId>").append(stsId).append("</StsId>");
            }
            if (orgnlInstrId != null) {
                sb.append("<OrgnlInstrId>").append(orgnlInstrId).append("</OrgnlInstrId>");
            }
            if (orgnlEndToEndId != null) {
                sb.append("<OrgnlEndToEndId>").append(orgnlEndToEndId).append("</OrgnlEndToEndId>");
            }
            if (code != null) {
                sb.append("<TxSts>").append(code).append("</TxSts>");
            }
            reason(sb, reasonCode, reasonText);
            sb.append("</TxInfAndSts>");
        }
    }
}
