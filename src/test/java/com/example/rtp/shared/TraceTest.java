package com.example.rtp.shared;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class TraceTest {

    static final String INCOMING = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    @Test
    void continuesAnIncomingTraceWithANewSpan() {
        try (var ignored = Trace.continueOrStart(INCOMING)) {
            assertThat(MDC.get("traceId")).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
            assertThat(Trace.currentTraceparent())
                    .startsWith("00-4bf92f3577b34da6a3ce929d0e0e4736-")
                    .doesNotContain("00f067aa0ba902b7")
                    .matches("00-[0-9a-f]{32}-[0-9a-f]{16}-01");
        }
        assertThat(Trace.currentTraceparent()).as("restored on close").isNull();
    }

    @Test
    void startsANewTraceForMissingOrMalformedInput() {
        for (String bad : new String[] {null, "", "garbage", "00-" + "0".repeat(32) + "-00f067aa0ba902b7-01"}) {
            try (var ignored = Trace.continueOrStart(bad)) {
                assertThat(Trace.currentTraceparent()).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-01")
                        .doesNotContain("0".repeat(32));
            }
        }
    }

    @Test
    void startIfAbsentKeepsAnActiveTrace() {
        try (var outer = Trace.continueOrStart(INCOMING)) {
            String before = Trace.currentTraceparent();
            try (var inner = Trace.startIfAbsent()) {
                assertThat(Trace.currentTraceparent()).isEqualTo(before);
            }
            assertThat(Trace.currentTraceparent()).isEqualTo(before);
        }
    }
}
