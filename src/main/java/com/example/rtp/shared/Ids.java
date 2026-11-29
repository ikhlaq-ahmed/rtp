package com.example.rtp.shared;

import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Our own identifiers. 32 lowercase hex chars (fits Max35Text): 48 bits of epoch millis, so ids sort
 * roughly by creation time and index well, then 80 random bits, so they never collide in practice.
 */
public final class Ids {

    private static final SecureRandom RANDOM = new SecureRandom();

    private Ids() {
    }

    public static String instrId() {
        return newId();
    }

    public static String newId() {
        byte[] random = new byte[10];
        RANDOM.nextBytes(random);
        return String.format("%012x", System.currentTimeMillis() & 0xFFFF_FFFF_FFFFL) + HexFormat.of().formatHex(random);
    }
}
