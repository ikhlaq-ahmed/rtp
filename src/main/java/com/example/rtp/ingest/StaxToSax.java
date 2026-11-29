package com.example.rtp.ingest;

import javax.xml.stream.Location;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.xml.sax.ContentHandler;
import org.xml.sax.Locator;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.AttributesImpl;

/**
 * Feeds one element subtree from a StAX reader into a SAX handler (e.g. a schema ValidatorHandler),
 * so a single Document can be validated out of a larger file without loading it.
 * On return the reader is positioned on the subtree's END_ELEMENT.
 */
final class StaxToSax {

    private StaxToSax() {
    }

    static void feedSubtree(XMLStreamReader r, ContentHandler h) throws XMLStreamException, SAXException {
        if (r.getEventType() != XMLStreamConstants.START_ELEMENT) {
            throw new IllegalStateException("Reader must be on a START_ELEMENT");
        }
        h.setDocumentLocator(new StaxLocator(r));
        h.startDocument();
        int depth = 0;
        while (true) {
            switch (r.getEventType()) {
                case XMLStreamConstants.START_ELEMENT -> {
                    for (int i = 0; i < r.getNamespaceCount(); i++) {
                        h.startPrefixMapping(nz(r.getNamespacePrefix(i)), nz(r.getNamespaceURI(i)));
                    }
                    AttributesImpl atts = new AttributesImpl();
                    for (int i = 0; i < r.getAttributeCount(); i++) {
                        atts.addAttribute(nz(r.getAttributeNamespace(i)), r.getAttributeLocalName(i),
                                qname(r.getAttributePrefix(i), r.getAttributeLocalName(i)), "CDATA", r.getAttributeValue(i));
                    }
                    h.startElement(nz(r.getNamespaceURI()), r.getLocalName(), qname(r.getPrefix(), r.getLocalName()), atts);
                    depth++;
                }
                case XMLStreamConstants.END_ELEMENT -> {
                    h.endElement(nz(r.getNamespaceURI()), r.getLocalName(), qname(r.getPrefix(), r.getLocalName()));
                    for (int i = 0; i < r.getNamespaceCount(); i++) {
                        h.endPrefixMapping(nz(r.getNamespacePrefix(i)));
                    }
                    if (--depth == 0) {
                        h.endDocument();
                        return;
                    }
                }
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE ->
                        h.characters(r.getTextCharacters(), r.getTextStart(), r.getTextLength());
                case XMLStreamConstants.ENTITY_REFERENCE ->
                        throw new XMLStreamException("Entity references are not allowed: &" + r.getLocalName() + ";", r.getLocation());
                default -> {
                    // comments and processing instructions carry no data
                }
            }
            r.next();
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String qname(String prefix, String local) {
        return prefix == null || prefix.isEmpty() ? local : prefix + ":" + local;
    }

    private record StaxLocator(XMLStreamReader r) implements Locator {
        public String getPublicId() {
            return location().getPublicId();
        }

        public String getSystemId() {
            return location().getSystemId();
        }

        public int getLineNumber() {
            return location().getLineNumber();
        }

        public int getColumnNumber() {
            return location().getColumnNumber();
        }

        private Location location() {
            return r.getLocation();
        }
    }
}
