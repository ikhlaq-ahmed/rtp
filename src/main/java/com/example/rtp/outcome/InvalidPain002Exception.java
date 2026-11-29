package com.example.rtp.outcome;

/** A message on the pain.002 queue that is not a schema-valid pain.002.001.03. Terminal: retrying can't fix it. */
public class InvalidPain002Exception extends RuntimeException {

    private final String msgId;

    public InvalidPain002Exception(String msgId, String message, Throwable cause) {
        super(message, cause);
        this.msgId = msgId;
    }

    /** GrpHdr/MsgId if it could be read at all, otherwise null. */
    public String msgId() {
        return msgId;
    }
}
