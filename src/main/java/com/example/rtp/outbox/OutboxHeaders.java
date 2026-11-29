package com.example.rtp.outbox;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/** Stores message headers in outbox.headers as sorted {@code name=value} lines. */
final class OutboxHeaders {

    private OutboxHeaders() {
    }

    static String encode(Map<String, String> headers) {
        StringBuilder sb = new StringBuilder();
        new TreeMap<>(headers).forEach((k, v) -> {
            if (k.contains("=") || k.contains("\n") || v.contains("\n")) {
                throw new IllegalArgumentException("Header cannot contain '=' in its name or a newline: " + k);
            }
            sb.append(k).append('=').append(v).append('\n');
        });
        return sb.toString();
    }

    static Map<String, String> decode(String encoded) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (encoded == null) {
            return headers;
        }
        for (String line : encoded.split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0) {
                headers.put(line.substring(0, eq), line.substring(eq + 1));
            }
        }
        return headers;
    }
}
