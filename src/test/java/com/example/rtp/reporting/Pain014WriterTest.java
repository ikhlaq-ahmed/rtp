package com.example.rtp.reporting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.rtp.reporting.StatusReport.Item;
import com.example.rtp.reporting.StatusReport.OriginalDocument;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class Pain014WriterTest {

    static final Instant NOW = Instant.parse("2026-11-28T09:01:00Z");
    static final OriginalDocument DOC = new OriginalDocument(7L, "CRED-MSG-1", LocalDateTime.of(2026, 11, 28, 8, 0),
            3, new BigDecimal("30.00000"));

    final Pain014Writer writer = new Pain014Writer("RTP Service", "COBADEFFXXX");

    @Test
    void transactionReportKeepsTheCreditorsReferencesAndCarriesOursAsAcctSvcrRef() {
        String xml = writer.write(new StatusReport("RPT-1", NOW, DOC, null, List.of(
                new Item("S-1", "OUR-1", "PMT-A", "CRED-INSTR-1", "E2E-1", "ACCP", null, null),
                new Item("S-2", "OUR-2", "PMT-A", null, "E2E-2", "RJCT", "AC04", "Closed account number"),
                new Item("S-3", "OUR-3", "PMT-B", null, "E2E-3", "ACSC", null, null))));

        assertThat(xml)
                .contains("xmlns=\"urn:iso:std:iso:20022:tech:xsd:pain.014.001.07\"")
                .contains("<MsgId>RPT-1</MsgId>")
                .contains("<OrgnlMsgId>CRED-MSG-1</OrgnlMsgId>", "<OrgnlMsgNmId>pain.013.001.07</OrgnlMsgNmId>")
                .contains("<OrgnlCreDtTm>2026-11-28T08:00:00</OrgnlCreDtTm>")
                .contains("<OrgnlInstrId>CRED-INSTR-1</OrgnlInstrId>", "<OrgnlEndToEndId>E2E-1</OrgnlEndToEndId>")
                .contains("<AcctSvcrRef>OUR-1</AcctSvcrRef>")
                .contains("<StsId>S-2</StsId>", "<TxSts>RJCT</TxSts>", "<Cd>AC04</Cd>",
                        "<AddtlInf>Closed account number</AddtlInf>")
                .contains("<AnyBIC>COBADEFFXXX</AnyBIC>")
                .doesNotContain("<GrpSts>");
        assertThat(xml.split("<OrgnlPmtInfAndSts>", -1)).as("one block per original PmtInf").hasSize(3);
        assertThat(xml.indexOf("<OrgnlPmtInfId>PMT-A</OrgnlPmtInfId>"))
                .isLessThan(xml.indexOf("<OrgnlPmtInfId>PMT-B</OrgnlPmtInfId>"));
    }

    @Test
    void missingPmtInfIdIsReportedAsNotProvided() {
        String xml = writer.write(new StatusReport("RPT-2", NOW, DOC, null, List.of(
                new Item("S-1", "OUR-1", null, null, null, "RJCT", "FF01", "Invalid file format"))));

        assertThat(xml).contains("<OrgnlPmtInfId>NOTPROVIDED</OrgnlPmtInfId>").doesNotContain("<OrgnlEndToEndId>");
    }

    @Test
    void groupRejectionCarriesTheDocumentTotalsAndNoTransactions() {
        String xml = writer.write(new StatusReport("RPT-3", NOW, DOC,
                new StatusReport.GroupStatus("RJCT", "AM10", "CtrlSum 30.00 but transactions sum to 31.00"), List.of()));

        assertThat(xml).contains("<GrpSts>RJCT</GrpSts>", "<Cd>AM10</Cd>", "<OrgnlNbOfTxs>3</OrgnlNbOfTxs>",
                        "<OrgnlCtrlSum>30.00</OrgnlCtrlSum>")
                .doesNotContain("<OrgnlPmtInfAndSts>");
    }

    @Test
    void anInvalidReportFailsBeforeAnythingIsWritten() {
        StatusReport tooLong = new StatusReport("RPT-4", NOW, DOC, null, List.of(
                new Item("S-1", "OUR-1", "PMT-A", null, "E2E-1", "TOO-LONG", null, null)));

        assertThatThrownBy(() -> writer.write(tooLong)).isInstanceOf(Pain014Writer.InvalidPain014Exception.class);
    }
}
