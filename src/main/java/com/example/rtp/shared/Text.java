package com.example.rtp.shared;

public final class Text {

    private Text() {
    }

    /** Clips to a column or ISO MaxNText length; null stays null. */
    public static String clip(String s, int max) {
        if (s == null || s.length() <= max) {
            return s;
        }
        return s.substring(0, max);
    }
}
