package com.example.rtp.ingest;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Hands the in-memory precheck result and Document ids to the batch step running for a file.
 * Nothing here needs to survive a crash: a resumed ingest reruns the precheck, which is deterministic.
 */
@Component
class IngestRuns {

    record DocumentRef(long id, String msgId) {
    }

    record Run(long fileId, PrecheckResult precheck, Map<Integer, DocumentRef> documentsByOrdinal) {

        DocumentRef document(int ordinal) {
            DocumentRef ref = documentsByOrdinal.get(ordinal);
            if (ref == null) {
                throw new IllegalStateException("File " + fileId + " has no Document with ordinal " + ordinal);
            }
            return ref;
        }

        String txError(int ordinal, int docSeq) {
            return precheck.documents().get(ordinal).txErrors().get(docSeq);
        }
    }

    private final Map<Long, Run> runs = new ConcurrentHashMap<>();

    void start(Run run) {
        if (runs.putIfAbsent(run.fileId(), run) != null) {
            throw new IllegalStateException("File " + run.fileId() + " is already being ingested");
        }
    }

    Run get(long fileId) {
        Run run = runs.get(fileId);
        if (run == null) {
            throw new IllegalStateException("No ingest run registered for file " + fileId);
        }
        return run;
    }

    void finish(long fileId) {
        runs.remove(fileId);
    }
}
