package com.example.rtp.exception;

import java.time.Instant;

/** One exception case, as listed by the REST API. Exactly one of instrId and inboundFileId may be set, or neither. */
public record ExceptionCase(long id, ExceptionCaseType type, String instrId, Long inboundFileId, String sourceMsgId,
                            Instant openedAt, Instant closedAt, String detail, String resolution) {

    public boolean open() {
        return closedAt == null;
    }
}
