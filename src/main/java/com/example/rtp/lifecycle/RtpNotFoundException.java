package com.example.rtp.lifecycle;

public class RtpNotFoundException extends RuntimeException {

    public RtpNotFoundException(String instrId) {
        super("No RTP with InstrId " + instrId);
    }
}
