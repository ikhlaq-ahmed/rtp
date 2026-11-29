package com.example.rtp.outcome;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.rtp.testsupport.Pain002Xml;
import org.junit.jupiter.api.Test;

class Pain002ReaderTest {

    final Pain002Reader reader = new Pain002Reader();

    @Test
    void readsEveryLevelWithReasons() {
        String xml = Pain002Xml.report("STS-1", "MSG-1").groupStatus("PART")
                .pmtInf("P1").status("PART")
                .tx(new Pain002Xml.Tx("S-1", "A", "E2E-A", "RJCT", "AC04", "Account closed"))
                .tx("B", "ACSC")
                .done()
                .pmtInf("P2").status("RJCT", "AM04").done()
                .xml();

        Pain002Report r = reader.read(xml);

        assertThat(r.msgId()).isEqualTo("STS-1");
        assertThat(r.orgnlMsgId()).isEqualTo("MSG-1");
        assertThat(r.orgnlMsgNmId()).isEqualTo("pain.001.001.03");
        assertThat(r.group()).isEqualTo(new StatusInfo("PART", null, null));
        assertThat(r.pmtInfs()).containsExactly(
                new PmtInfReport("P1", new StatusInfo("PART", null, null), java.util.List.of(
                        new TxReport("S-1", "A", "E2E-A", new StatusInfo("RJCT", "AC04", "Account closed")),
                        new TxReport(null, "B", null, new StatusInfo("ACSC", null, null)))),
                new PmtInfReport("P2", new StatusInfo("RJCT", "AM04", null), java.util.List.of()));
    }

    @Test
    void levelsWithoutStatusReadAsNone() {
        Pain002Report r = reader.read(Pain002Xml.report("STS-2", "MSG-1").pmtInf("P1").tx("A", null).done().xml());

        assertThat(r.group()).isEqualTo(StatusInfo.NONE);
        assertThat(r.pmtInfs().getFirst().status()).isEqualTo(StatusInfo.NONE);
        assertThat(r.pmtInfs().getFirst().txs().getFirst().status()).isEqualTo(StatusInfo.NONE);
    }

    @Test
    void proprietaryReasonGoesIntoTheText() {
        String xml = Pain002Xml.report("STS-3", "MSG-1").xml().replace("</OrgnlMsgNmId>",
                "</OrgnlMsgNmId><GrpSts>RJCT</GrpSts><StsRsnInf><Rsn><Prtry>LIMIT</Prtry></Rsn>"
                        + "<AddtlInf>Daily limit</AddtlInf></StsRsnInf>");

        assertThat(reader.read(xml).group()).isEqualTo(new StatusInfo("RJCT", null, "LIMIT: Daily limit"));
    }

    @Test
    void schemaInvalidMessageIsRejectedWithItsMsgIdWhenReadable() {
        String xml = Pain002Xml.report("STS-BAD", "MSG-1").groupStatus("NOPE").xml();

        assertThatThrownBy(() -> reader.read(xml))
                .isInstanceOfSatisfying(InvalidPain002Exception.class, e -> assertThat(e.msgId()).isEqualTo("STS-BAD"))
                .hasMessageContaining("NOPE");
    }

    @Test
    void notXmlAtAllIsRejected() {
        assertThatThrownBy(() -> reader.read("hello"))
                .isInstanceOfSatisfying(InvalidPain002Exception.class, e -> assertThat(e.msgId()).isNull());
    }

    @Test
    void anotherMessageTypeIsRejected() {
        String pain001 = "<Document xmlns=\"urn:iso:std:iso:20022:tech:xsd:pain.001.001.03\"/>";

        assertThatThrownBy(() -> reader.read(pain001)).isInstanceOf(InvalidPain002Exception.class);
    }

    @Test
    void externalEntitiesAreNeverResolved() {
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE d [<!ENTITY x SYSTEM \"file:///c:/windows/win.ini\">]>"
                + Pain002Xml.report("&x;", "MSG-1").xml().replace("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n", "");

        assertThatThrownBy(() -> reader.read(xxe)).isInstanceOf(InvalidPain002Exception.class);
    }
}
