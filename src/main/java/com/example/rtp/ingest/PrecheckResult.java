package com.example.rtp.ingest;

import java.util.List;

/** Outcome of the first, read-only pass over an Inbound File. {@code fatalError} rejects the whole file. */
public record PrecheckResult(List<DocumentSummary> documents, String fatalError) {

    static PrecheckResult fatal(String error) {
        return new PrecheckResult(List.of(), error);
    }

    public boolean isFatal() {
        return fatalError != null;
    }
}
