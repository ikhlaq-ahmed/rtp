package com.example.rtp.ingest;

/** Published after an Inbound File is ACCEPTED and all its RTPs are committed. */
public record InboundFileLoaded(long fileId) {
}
