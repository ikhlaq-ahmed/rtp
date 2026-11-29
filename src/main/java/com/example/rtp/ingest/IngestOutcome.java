package com.example.rtp.ingest;

public record IngestOutcome(long fileId, InboundFileStatus status) {
}
