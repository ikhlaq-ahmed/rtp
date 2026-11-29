package com.example.rtp.ingest;

/** Why an RTP is a Validation Failure: an ISO external status reason code and a short text (Max105Text). */
public record FieldFailure(String reasonCode, String text) {

    /** pain.014 reason FF01: invalid file format (here: the transaction failed XSD validation). */
    static FieldFailure schemaInvalid(String detail) {
        return new FieldFailure("FF01", detail);
    }
}
