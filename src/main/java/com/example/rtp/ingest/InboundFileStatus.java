package com.example.rtp.ingest;

/** Mirrors ck_inbound_file_status. RECEIVED means "registered but not fully loaded yet". */
public enum InboundFileStatus {
    RECEIVED,
    ACCEPTED,
    REJECTED_DUPLICATE,
    REJECTED_CONTROL_TOTALS,
    REJECTED_SCHEMA;

    public boolean isComplete() {
        return this != RECEIVED;
    }
}
