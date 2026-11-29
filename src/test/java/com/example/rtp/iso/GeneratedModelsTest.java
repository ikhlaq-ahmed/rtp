package com.example.rtp.iso;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBElement;
import java.io.StringReader;
import java.io.StringWriter;
import javax.xml.transform.stream.StreamSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Proves each generated ISO 20022 package binds at runtime and round-trips its root element. */
class GeneratedModelsTest {

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "com.example.rtp.iso.pain013, urn:iso:std:iso:20022:tech:xsd:pain.013.001.07, CdtrPmtActvtnReq",
            "com.example.rtp.iso.pain014, urn:iso:std:iso:20022:tech:xsd:pain.014.001.07, CdtrPmtActvtnReqStsRpt",
            "com.example.rtp.iso.pain001, urn:iso:std:iso:20022:tech:xsd:pain.001.001.03, CstmrCdtTrfInitn",
            "com.example.rtp.iso.pain002, urn:iso:std:iso:20022:tech:xsd:pain.002.001.03, CstmrPmtStsRpt"})
    void packageBindsAndRoundTripsItsDocument(String pkg, String namespace, String rootChild) throws Exception {
        JAXBContext ctx = JAXBContext.newInstance(pkg);
        String xml = "<Document xmlns=\"" + namespace + "\"><" + rootChild + "><GrpHdr><MsgId>M-1</MsgId></GrpHdr></"
                + rootChild + "></Document>";

        Class<?> documentType = Class.forName(pkg + ".Document");
        JAXBElement<?> parsed = ctx.createUnmarshaller().unmarshal(new StreamSource(new StringReader(xml)), documentType);
        StringWriter out = new StringWriter();
        ctx.createMarshaller().marshal(parsed, out);

        assertThat(parsed.getValue()).isInstanceOf(documentType);
        assertThat(out.toString()).contains("<MsgId>M-1</MsgId>").contains(namespace);
    }
}
