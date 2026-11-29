package com.example.rtp.shared;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Runtime on/off switches for the event-driven steps, on top of their configuration (rtp.decision.auto,
 * rtp.payment.auto): both must be on for the step to run. In memory only; a restart turns every switch back on.
 * Off, the work still happens, later: the Decision sweeper and the pain.001 schedule pick it up.
 */
@Component
public class RuntimeSwitches {

    /** Decide a file's RTPs as soon as the file is loaded. */
    public static final String DECIDE_ON_LOAD = "decide-on-load";
    /** Build pain.001 right after each round of Decisions. */
    public static final String BUILD_AFTER_DECISIONS = "build-after-decisions";

    private final Map<String, Boolean> switches = new ConcurrentHashMap<>(Map.of(DECIDE_ON_LOAD, true, BUILD_AFTER_DECISIONS, true));

    public boolean isOn(String name) {
        return switches.getOrDefault(name, true);
    }

    public boolean set(String name, boolean on) {
        if (!switches.containsKey(name)) {
            throw new IllegalArgumentException("Unknown switch " + name + "; one of " + switches.keySet());
        }
        switches.put(name, on);
        return on;
    }

    public Map<String, Boolean> all() {
        return Map.copyOf(switches);
    }
}
