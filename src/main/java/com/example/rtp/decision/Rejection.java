package com.example.rtp.decision;

/** A reject Decision: an ISO 20022 external status reason code and a short text (Max105Text). */
public record Rejection(String reasonCode, String text) {
}
