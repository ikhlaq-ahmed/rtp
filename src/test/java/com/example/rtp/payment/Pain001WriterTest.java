package com.example.rtp.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.rtp.iso.pain001.CreditTransferTransactionInformation10;
import com.example.rtp.iso.pain001.Document;
import com.example.rtp.iso.pain001.PaymentInstructionInformation3;
import jakarta.xml.bind.JAXBContext;
import java.io.StringReader;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import javax.xml.transform.stream.StreamSource;
import org.junit.jupiter.api.Test;

class Pain001WriterTest {

    static final LocalDate D1 = LocalDate.of(2026, 11, 30);
    final Pain001Writer writer = new Pain001Writer("Our Bank RTP Service", "COBADEFFXXX");

    @Test
    void writesASchemaValidPain001CarryingOurInstrIdAndTheCreditorsEndToEndId() throws Exception {
        PaymentLine withRef = new PaymentLine("OUR-INSTR-1", "CRED-E2E-1", new BigDecimal("10.50"),
                new PaymentGroupKey("DE89370400440532013000", D1, "SEPA", "INST"),
                "Debtor One", "Creditor Ltd", "FR1420041010050500013M02606", "BNPAFRPPXXX", null, "RF18539007547034");
        PaymentLine withText = new PaymentLine("OUR-INSTR-2", "CRED-E2E-2", new BigDecimal("4.50"),
                new PaymentGroupKey("DE89370400440532013000", D1, "SEPA", "INST"),
                "Debtor One", "Creditor Ltd", "FR1420041010050500013M02606", null, "Invoice 42", null);
        PlannedFile file = new PlannedFile("MSG-1", List.of(
                new PlannedPmtInf("PMTINF-1", withRef.key(), List.of(withRef, withText))));

        String xml = writer.write(file, Instant.parse("2026-11-28T09:00:00Z"));

        Document doc = parse(xml);
        var grpHdr = doc.getCstmrCdtTrfInitn().getGrpHdr();
        assertThat(grpHdr.getMsgId()).isEqualTo("MSG-1");
        assertThat(grpHdr.getNbOfTxs()).isEqualTo("2");
        assertThat(grpHdr.getCtrlSum()).isEqualByComparingTo("15.00");
        PaymentInstructionInformation3 pmtInf = doc.getCstmrCdtTrfInitn().getPmtInf().getFirst();
        assertThat(pmtInf.getPmtInfId()).isEqualTo("PMTINF-1");
        assertThat(pmtInf.getReqdExctnDt().toXMLFormat()).isEqualTo("2026-11-30");
        assertThat(pmtInf.getDbtrAcct().getId().getIBAN()).isEqualTo("DE89370400440532013000");
        assertThat(pmtInf.getDbtrAgt().getFinInstnId().getBIC()).isEqualTo("COBADEFFXXX");
        assertThat(pmtInf.getPmtTpInf().getSvcLvl().getCd()).isEqualTo("SEPA");
        assertThat(pmtInf.getPmtTpInf().getLclInstrm().getCd()).isEqualTo("INST");
        assertThat(pmtInf.getNbOfTxs()).isEqualTo("2");

        CreditTransferTransactionInformation10 tx1 = pmtInf.getCdtTrfTxInf().get(0);
        assertThat(tx1.getPmtId().getInstrId()).isEqualTo("OUR-INSTR-1");
        assertThat(tx1.getPmtId().getEndToEndId()).isEqualTo("CRED-E2E-1");
        assertThat(tx1.getAmt().getInstdAmt().getValue()).isEqualByComparingTo("10.50");
        assertThat(tx1.getAmt().getInstdAmt().getCcy()).isEqualTo("EUR");
        assertThat(tx1.getCdtrAcct().getId().getIBAN()).isEqualTo("FR1420041010050500013M02606");
        assertThat(tx1.getCdtrAgt().getFinInstnId().getBIC()).isEqualTo("BNPAFRPPXXX");
        assertThat(tx1.getRmtInf().getStrd().getFirst().getCdtrRefInf().getRef()).isEqualTo("RF18539007547034");

        CreditTransferTransactionInformation10 tx2 = pmtInf.getCdtTrfTxInf().get(1);
        assertThat(tx2.getCdtrAgt()).isNull();
        assertThat(tx2.getRmtInf().getUstrd()).containsExactly("Invoice 42");
    }

    @Test
    void refusesToProduceASchemaInvalidFile() {
        PaymentLine noEndToEnd = new PaymentLine("I-1", null, new BigDecimal("1.00"),
                new PaymentGroupKey("DE89370400440532013000", D1, "SEPA", null),
                "Debtor", "Creditor", "FR1420041010050500013M02606", null, null, null);
        PlannedFile file = new PlannedFile("MSG-1", List.of(new PlannedPmtInf("P-1", noEndToEnd.key(), List.of(noEndToEnd))));

        assertThatThrownBy(() -> writer.write(file, Instant.now()))
                .isInstanceOf(Pain001Writer.InvalidPain001Exception.class)
                .hasMessageContaining("EndToEndId");
    }

    private static Document parse(String xml) throws Exception {
        return JAXBContext.newInstance(Document.class).createUnmarshaller()
                .unmarshal(new StreamSource(new StringReader(xml)), Document.class).getValue();
    }
}
