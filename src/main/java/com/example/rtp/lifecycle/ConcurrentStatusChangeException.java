package com.example.rtp.lifecycle;

/** Another transaction changed the RTP between read and write. Retryable. */
public class ConcurrentStatusChangeException extends RuntimeException {

    public ConcurrentStatusChangeException(String instrId, int expectedVersion) {
        super("RTP " + instrId + " was changed concurrently (expected version " + expectedVersion + ")");
    }
}
