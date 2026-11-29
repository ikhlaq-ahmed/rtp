package com.example.rtp.observability;

import com.example.rtp.exception.ExceptionCaseType;
import com.example.rtp.lifecycle.RtpStatus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Metrics per state (plan rule 11), read from the database on a schedule so a scrape never queries it:
 * <ul>
 *   <li>{@code rtp.rtps{status}}: RTPs in each lifecycle status. In-progress statuses are counted live (an index
 *       seek over the few RTPs in that status); final statuses come from running totals ({@link FinishedTally}),
 *       because counting every RTP ever stored does not scale (7 million a day).</li>
 *   <li>{@code rtp.exception_cases.open{type}}: open exception cases</li>
 *   <li>{@code rtp.outbox.pending}, {@code rtp.outbox.dead}: messages waiting to be sent, and given up on</li>
 *   <li>{@code rtp.reports.due}: RTPs with a status change not yet in a Status Report</li>
 *   <li>{@code rtp.payments.held}: accepted RTPs held out of pain.001</li>
 * </ul>
 * Event counters live where the events happen: rtp.files.ingested, rtp.pain002.received, rtp.sla.timeouts,
 * rtp.status_reports.written, rtp.outbox.published / failed, rtp.dlq.forwarded.
 */
@Component
public class StateGauges {

    private static final Logger log = LoggerFactory.getLogger(StateGauges.class);

    private final JdbcClient jdbc;
    private final FinishedTally finished;
    private final Map<RtpStatus, AtomicLong> byStatus = new EnumMap<>(RtpStatus.class);
    private final Map<ExceptionCaseType, AtomicLong> openCases = new EnumMap<>(ExceptionCaseType.class);
    private final AtomicLong outboxPending = new AtomicLong();
    private final AtomicLong outboxDead = new AtomicLong();
    private final AtomicLong reportsDue = new AtomicLong();
    private final AtomicLong paymentsHeld = new AtomicLong();

    StateGauges(JdbcClient jdbc, FinishedTally finished, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.finished = finished;
        for (RtpStatus s : RtpStatus.values()) {
            AtomicLong v = new AtomicLong();
            byStatus.put(s, v);
            Gauge.builder("rtp.rtps", v, AtomicLong::get).tag("status", s.name())
                    .description("RTPs by current status").register(meters);
        }
        for (ExceptionCaseType t : ExceptionCaseType.values()) {
            AtomicLong v = new AtomicLong();
            openCases.put(t, v);
            Gauge.builder("rtp.exception_cases.open", v, AtomicLong::get).tag("type", t.name()).register(meters);
        }
        Gauge.builder("rtp.outbox.pending", outboxPending, AtomicLong::get).register(meters);
        Gauge.builder("rtp.outbox.dead", outboxDead, AtomicLong::get).register(meters);
        Gauge.builder("rtp.reports.due", reportsDue, AtomicLong::get).register(meters);
        Gauge.builder("rtp.payments.held", paymentsHeld, AtomicLong::get).register(meters);
    }

    @Scheduled(fixedDelayString = "${rtp.metrics.refresh-interval:PT30S}")
    void scheduled() {
        try {
            refresh();
        } catch (RuntimeException e) {
            log.warn("Refreshing state gauges failed", e);
        }
    }

    public synchronized void refresh() {
        finished.advance();
        Map<RtpStatus, Long> counts = new EnumMap<>(finished.totals());
        for (RtpStatus s : RtpStatus.values()) {
            if (!s.isFinal()) {
                counts.put(s, count("SELECT COUNT(*) FROM rtp WHERE current_status = '" + s.name() + "'"));
            }
        }
        byStatus.forEach((s, v) -> v.set(counts.getOrDefault(s, 0L)));

        Map<ExceptionCaseType, Long> cases = new EnumMap<>(ExceptionCaseType.class);
        jdbc.sql("SELECT case_type, COUNT(*) FROM exception_case WHERE closed_at IS NULL GROUP BY case_type")
                .query((rs, i) -> cases.put(ExceptionCaseType.valueOf(rs.getString(1)), rs.getLong(2))).list();
        openCases.forEach((t, v) -> v.set(cases.getOrDefault(t, 0L)));

        outboxPending.set(count("SELECT COUNT(*) FROM outbox WHERE published_at IS NULL AND failed_at IS NULL"));
        outboxDead.set(count("SELECT COUNT(*) FROM outbox WHERE failed_at IS NOT NULL"));
        reportsDue.set(count("SELECT COUNT(*) FROM rtp WHERE report_due = 1"));
        // A held RTP is accepted (or timed out from accepted) and not in a pain.001: seek on the status index, not a scan.
        paymentsHeld.set(count("""
                SELECT COUNT(*) FROM rtp WHERE current_status IN ('RTP_ACCEPTED', 'TIMED_OUT')
                AND payment_hold IS NOT NULL AND pain001_msg_id IS NULL"""));
    }

    /** The values of the last refresh, for the inspection API's overview (no counting of its own). */
    public synchronized Map<String, Object> snapshot() {
        Map<String, Long> rtps = new java.util.LinkedHashMap<>();
        byStatus.forEach((s, v) -> { if (v.get() > 0) rtps.put(s.name(), v.get()); });
        Map<String, Long> cases = new java.util.LinkedHashMap<>();
        openCases.forEach((t, v) -> { if (v.get() > 0) cases.put(t.name(), v.get()); });
        return Map.of("rtpsByStatus", rtps, "openExceptionsByType", cases, "outboxPending", outboxPending.get(),
                "outboxFailed", outboxDead.get(), "reportsDue", reportsDue.get(), "paymentsHeld", paymentsHeld.get());
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }
}
