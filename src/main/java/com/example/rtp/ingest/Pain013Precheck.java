package com.example.rtp.ingest;

import com.example.rtp.shared.SecureXml;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.validation.Schema;
import javax.xml.validation.ValidatorHandler;
import org.xml.sax.SAXException;

/**
 * First pass over an Inbound File: read-only, streaming, no database. Finds every pain.013 Document
 * at any depth (so both "one Document" and "many Documents in an envelope" layouts work), validates
 * each against the XSD, and measures its real NbOfTxs and CtrlSum.
 *
 * <p>Runs before anything is loaded so that a control-totals mismatch rejects the whole file
 * without having to undo committed chunks (plan rule 4).
 */
public class Pain013Precheck {

    private final Schema schema;

    public Pain013Precheck(Schema schema) {
        this.schema = schema;
    }

    public PrecheckResult run(Path file) {
        List<DocumentSummary> documents = new ArrayList<>();
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
            XMLStreamReader r = SecureXml.inputFactory().createXMLStreamReader(in);
            try {
                while (r.hasNext()) {
                    int event = r.next();
                    if (event == XMLStreamConstants.START_ELEMENT && isPain013Document(r)) {
                        DocumentScan scan = scan(r, documents.size());
                        if (scan.hasDocumentErrors()) {
                            return PrecheckResult.fatal(scan.documentErrors());
                        }
                        documents.add(scan.summary());
                    }
                }
            } finally {
                r.close();
            }
        } catch (XMLStreamException e) {
            return PrecheckResult.fatal("Not well-formed XML: " + e.getMessage());
        } catch (SAXException e) {
            return PrecheckResult.fatal("Schema validation aborted: " + e.getMessage());
        } catch (IOException e) {
            return PrecheckResult.fatal("Cannot read file: " + e.getMessage());
        }
        if (documents.isEmpty()) {
            return PrecheckResult.fatal("File contains no pain.013 Document (" + Pain013Schema.NAMESPACE + ")");
        }
        return new PrecheckResult(List.copyOf(documents), null);
    }

    private DocumentScan scan(XMLStreamReader r, int ordinal) throws XMLStreamException, SAXException {
        DocumentScan scan = new DocumentScan(ordinal);
        ValidatorHandler validator = schema.newValidatorHandler();
        validator.setErrorHandler(scan.errorHandler());
        validator.setContentHandler(scan);
        StaxToSax.feedSubtree(r, validator);
        return scan;
    }

    static boolean isPain013Document(XMLStreamReader r) {
        return "Document".equals(r.getLocalName()) && Pain013Schema.NAMESPACE.equals(r.getNamespaceURI());
    }
}
