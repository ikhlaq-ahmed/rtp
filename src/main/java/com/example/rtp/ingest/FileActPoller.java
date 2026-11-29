package com.example.rtp.ingest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Polls the inbox and ingests each file in turn. One poller per deployment: two instances would race on
 * the same files (safe thanks to SHA-256 dedupe, but wasteful). A failure on one file never stops the rest.
 */
class FileActPoller {

    private static final Logger log = LoggerFactory.getLogger(FileActPoller.class);

    private final FileActInbox inbox;
    private final IngestService ingest;

    FileActPoller(FileActInbox inbox, IngestService ingest) {
        this.inbox = inbox;
        this.ingest = ingest;
    }

    @Scheduled(fixedDelayString = "${rtp.fileact.poll-interval:PT10S}")
    void poll() {
        for (FileActInbox.Pending p : inbox.pending()) {
            try {
                IngestOutcome outcome = p.recovered() ? ingest.ingestRecovered(p.path()) : ingest.ingest(p.path());
                inbox.complete(p.path(), outcome);
            } catch (RuntimeException e) {
                log.error("Ingest of {} failed; it is retried on the next poll", p.path(), e);
            }
        }
    }
}
