package com.example.rtp.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.rtp.testsupport.Pain013Xml;
import com.example.rtp.testsupport.Pain013Xml.Tx;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Pain013PrecheckTest {

    @TempDir Path dir;

    private final Pain013Precheck precheck = new Pain013Precheck(Pain013Schema.load());

    @Test
    void singleValidDocumentHasMatchingTotalsAndNoErrors() throws IOException {
        PrecheckResult result = run(Pain013Xml.document("MSG-1").withTransactions(3).xml());

        assertThat(result.isFatal()).isFalse();
        assertThat(result.documents()).singleElement().satisfies(doc -> {
            assertThat(doc.ordinal()).isZero();
            assertThat(doc.msgId()).isEqualTo("MSG-1");
            assertThat(doc.initgPtyKey()).isEqualTo("CRDTFRPPXXX");
            assertThat(doc.countedTxs()).isEqualTo(3);
            assertThat(doc.countedSum()).isEqualByComparingTo("30.00");
            assertThat(doc.controlTotalsMismatch()).isEmpty();
            assertThat(doc.txErrors()).isEmpty();
        });
    }

    @Test
    void findsEveryDocumentInsideAnEnvelope() throws IOException {
        PrecheckResult result = run(Pain013Xml.file(
                Pain013Xml.document("MSG-A").withTransactions(2),
                Pain013Xml.document("MSG-B").withTransactions(5)));

        assertThat(result.isFatal()).isFalse();
        assertThat(result.documents())
                .extracting(DocumentSummary::ordinal, DocumentSummary::msgId, DocumentSummary::countedTxs)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(0, "MSG-A", 2),
                        org.assertj.core.groups.Tuple.tuple(1, "MSG-B", 5));
    }

    @Test
    void wrongNbOfTxsIsAControlTotalsMismatch() throws IOException {
        PrecheckResult result = run(Pain013Xml.document("MSG-1").withTransactions(3).nbOfTxs("4").xml());

        assertThat(result.documents().getFirst().controlTotalsMismatch()).hasValueSatisfying(m -> {
            assertThat(m.reasonCode()).isEqualTo("AM18");
            assertThat(m.text()).contains("NbOfTxs 4").contains("counted 3");
        });
    }

    @Test
    void wrongCtrlSumIsAControlTotalsMismatch() throws IOException {
        PrecheckResult result = run(Pain013Xml.document("MSG-1").withTransactions(3).ctrlSum("30.01").xml());

        assertThat(result.documents().getFirst().controlTotalsMismatch()).hasValueSatisfying(m -> {
            assertThat(m.reasonCode()).isEqualTo("AM10");
            assertThat(m.text()).contains("30.01").contains("30.00");
        });
    }

    @Test
    void ctrlSumIsOptionalAndThenOnlyTheCountIsChecked() throws IOException {
        PrecheckResult result = run(Pain013Xml.document("MSG-1").withTransactions(2).withoutCtrlSum().xml());

        DocumentSummary doc = result.documents().getFirst();
        assertThat(doc.declaredCtrlSum()).isNull();
        assertThat(doc.controlTotalsMismatch()).isEmpty();
    }

    @Test
    void schemaErrorInsideATransactionIsPinnedToThatTransaction() throws IOException {
        String xml = Pain013Xml.document("MSG-1")
                .pmtInf("P1")
                .tx("E2E-1", "10.00")
                .tx(Tx.of("E2E-2", "10.00").withRawPmtId("<PmtId><InstrId>NO-E2E</InstrId></PmtId>"))
                .tx("E2E-3", "10.00")
                .done().xml();

        PrecheckResult result = run(xml);

        assertThat(result.isFatal()).isFalse();
        DocumentSummary doc = result.documents().getFirst();
        assertThat(doc.countedTxs()).isEqualTo(3);
        assertThat(doc.txErrors()).containsOnlyKeys(1);
        assertThat(doc.txErrors().get(1)).containsIgnoringCase("EndToEndId");
    }

    @Test
    void schemaErrorOutsideAnyTransactionIsFatal() throws IOException {
        PrecheckResult result = run(Pain013Xml.document("MSG-1").withTransactions(1)
                .grpHdrExtra("<Unexpected>x</Unexpected>").xml());

        assertThat(result.isFatal()).isTrue();
        assertThat(result.fatalError()).contains("Unexpected");
    }

    @Test
    void malformedXmlIsFatal() throws IOException {
        PrecheckResult result = run("<Document xmlns=\"" + Pain013Xml.NS + "\"><CdtrPmtActvtnReq>");

        assertThat(result.isFatal()).isTrue();
    }

    @Test
    void fileWithoutAnyPain013DocumentIsFatal() throws IOException {
        PrecheckResult result = run("<Documents><Other/></Documents>");

        assertThat(result.isFatal()).isTrue();
        assertThat(result.fatalError()).contains("no pain.013 Document");
    }

    @Test
    void doctypeIsRefusedSoExternalEntitiesCannotBeResolved() throws IOException {
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE d [<!ENTITY x SYSTEM \"file:///c:/windows/win.ini\">]>"
                + Pain013Xml.document("MSG-1").withTransactions(1).xml().replace("<?xml version=\"1.0\" encoding=\"UTF-8\"?>", "")
                        .replace("<MsgId>MSG-1</MsgId>", "<MsgId>&x;</MsgId>");

        PrecheckResult result = run(xxe);

        assertThat(result.isFatal()).isTrue();
    }

    @Test
    void totalsAreComparedNumericallyNotTextually() throws IOException {
        PrecheckResult result = run(Pain013Xml.document("MSG-1").withTransactions(3).ctrlSum("30").xml());

        assertThat(result.documents().getFirst().declaredCtrlSum()).isEqualByComparingTo(new BigDecimal("30"));
        assertThat(result.documents().getFirst().controlTotalsMismatch()).isEmpty();
    }

    private PrecheckResult run(String xml) throws IOException {
        Path file = dir.resolve("in-" + System.nanoTime() + ".xml");
        Files.writeString(file, xml);
        return precheck.run(file);
    }
}
