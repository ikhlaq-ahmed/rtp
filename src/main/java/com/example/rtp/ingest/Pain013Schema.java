package com.example.rtp.ingest;

import com.example.rtp.shared.Xsd;
import javax.xml.validation.Schema;

/** The compiled pain.013 XSD. Thread-safe; compile once. */
public final class Pain013Schema {

    public static final String NAMESPACE = "urn:iso:std:iso:20022:tech:xsd:pain.013.001.07";

    private Pain013Schema() {
    }

    public static Schema load() {
        return Xsd.load("/xsd/pain.013.001.07.xsd");
    }
}
