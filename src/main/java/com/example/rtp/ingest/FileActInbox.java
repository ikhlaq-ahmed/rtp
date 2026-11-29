package com.example.rtp.ingest;

import java.nio.file.Path;
import java.util.List;

/**
 * Where Inbound Files arrive. The transport (directory drop today, maybe a company FileAct adapter later)
 * stays behind this interface so the ingest never depends on it.
 */
public interface FileActInbox {

    /**
     * A file to ingest.
     *
     * @param recovered the service had already taken this file before it stopped (crash, kill, restart): it is
     *                  our own unfinished work, never a creditor's resend, so it must not be called a duplicate
     */
    record Pending(Path path, boolean recovered) {
    }

    /** Files ready to ingest: recovered ones first, then new arrivals, oldest first. */
    List<Pending> pending();

    /** Called after each ingest. Incomplete outcomes (RECEIVED) must leave the file for the next poll. */
    void complete(Path file, IngestOutcome outcome);
}
