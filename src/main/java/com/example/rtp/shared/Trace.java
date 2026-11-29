package com.example.rtp.shared;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.regex.Pattern;
import org.slf4j.MDC;

/**
 * Minimal W3C Trace Context (traceparent) propagation through MDC, until the company tracing framework replaces
 * it (docs/plan.md, infra). Entry points (a file, a pain.002, a scheduled run) open a scope; outbound messages
 * carry the current traceparent as a header, so a Payment can be followed from pain.013 to pain.002 and pain.014.
 */
public final class Trace {

    public static final String HEADER = "traceparent";
    static final String TRACE_ID = "traceId";
    static final String SPAN_ID = "spanId";

    private static final Pattern TRACEPARENT = Pattern.compile("00-([0-9a-f]{32})-([0-9a-f]{16})-[0-9a-f]{2}");
    private static final SecureRandom RANDOM = new SecureRandom();

    private Trace() {
    }

    /** Restores the previous trace ids on close. */
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    /** Starts a new trace, or continues the one in {@code traceparent} with a new span when it is valid. */
    public static Scope continueOrStart(String traceparent) {
        String previousTrace = MDC.get(TRACE_ID);
        String previousSpan = MDC.get(SPAN_ID);
        var m = traceparent == null ? null : TRACEPARENT.matcher(traceparent.trim());
        String traceId = m != null && m.matches() && !m.group(1).equals("0".repeat(32)) ? m.group(1) : hex(16);
        MDC.put(TRACE_ID, traceId);
        MDC.put(SPAN_ID, hex(8));
        return () -> {
            restore(TRACE_ID, previousTrace);
            restore(SPAN_ID, previousSpan);
        };
    }

    /** A new trace unless one is already active (then a no-op scope). */
    public static Scope startIfAbsent() {
        return MDC.get(TRACE_ID) == null ? continueOrStart(null) : () -> { };
    }

    /** The current traceparent, or null outside any trace. */
    public static String currentTraceparent() {
        String traceId = MDC.get(TRACE_ID);
        String spanId = MDC.get(SPAN_ID);
        return traceId == null || spanId == null ? null : "00-" + traceId + "-" + spanId + "-01";
    }

    private static void restore(String key, String value) {
        if (value == null) {
            MDC.remove(key);
        } else {
            MDC.put(key, value);
        }
    }

    private static String hex(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }
}
