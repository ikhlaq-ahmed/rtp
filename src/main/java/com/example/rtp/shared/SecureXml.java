package com.example.rtp.shared;

import javax.xml.stream.XMLInputFactory;

/** StAX factory hardened against XXE: no DTDs, no external entities. Use it for every inbound XML. */
public final class SecureXml {

    private static final XMLInputFactory INPUT = create();

    private SecureXml() {
    }

    public static XMLInputFactory inputFactory() {
        return INPUT;
    }

    private static XMLInputFactory create() {
        XMLInputFactory f = XMLInputFactory.newFactory();
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        f.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false);
        f.setProperty(XMLInputFactory.IS_COALESCING, true);
        return f;
    }
}
