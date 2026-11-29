package com.example.rtp.observability;

import com.example.rtp.lifecycle.RtpStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Running totals of RTPs in each final status (rtp_tally), so nothing has to count the whole rtp table: at
 * 7 million RTPs a day that table grows by billions of rows a year. A final status is never left, so each total
 * only grows, and {@link #advance()} adds the status_history rows written since the last call, a bounded range of
 * the primary key.
 *
 * <p>Identity values are taken at insert but become visible at commit, so a row with a lower id can appear after a
 * higher one. Rows are counted only once their id is older than {@code rtp.metrics.tally-lag} (2 minutes): far
 * longer than any transaction here. {@link #recount()} rebuilds the totals from scratch, for repair.
 */
@Component
public class FinishedTally {

    static final List<RtpStatus> FINAL = Arrays.stream(RtpStatus.values()).filter(RtpStatus::isFinal).toList();
    private static final String WATERMARK = "watermark";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Duration lag;
    private final long chunk;
    /** (time, MAX(status_history.id)) samples; the newest one older than the lag bounds the next range. */
    private final Deque<long[]> samples = new ArrayDeque<>();

    FinishedTally(JdbcClient jdbc, TransactionTemplate tx, Clock clock,
                  @Value("${rtp.metrics.tally-lag:PT2M}") Duration lag,
                  @Value("${rtp.metrics.tally-chunk:200000}") long chunk) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.clock = clock;
        this.lag = lag;
        this.chunk = chunk;
    }

    /** Adds what changed since the last call. Returns how many RTPs reached a final status in that range. */
    public synchronized long advance() {
        Instant now = clock.instant();
        Long max = jdbc.sql("SELECT MAX(id) FROM status_history").query(Long.class).optional().orElse(null);
        samples.addLast(new long[] {now.toEpochMilli(), max == null ? 0 : max});
        long cutoff = now.minus(lag).toEpochMilli();
        long upper = -1;
        while (!samples.isEmpty() && samples.peekFirst()[0] <= cutoff) {
            upper = samples.pollFirst()[1];
        }
        if (upper < 0) {
            return 0;   // nothing old enough yet (just started)
        }
        samples.addFirst(new long[] {cutoff, upper});   // keep it: the next call may need it again
        long target = upper;
        Long done = tx.execute(s -> {
            long from = jdbc.sql("SELECT tally FROM rtp_tally WHERE name = :n").param("n", WATERMARK).query(Long.class).single();
            // Skip any empty stretch of ids (after a data reset, or rolled-back inserts) in one step.
            Long next = jdbc.sql("SELECT MIN(id) FROM status_history WHERE id > :from").param("from", from)
                    .query(Long.class).optional().orElse(null);
            if (next == null || next > target) {
                return 0L;
            }
            long to = Math.min(target, next - 1 + chunk);
            Map<String, Long> deltas = new java.util.HashMap<>();
            jdbc.sql("""
                            SELECT to_status, COUNT(*) FROM status_history
                            WHERE id > :from AND id <= :to AND to_status IN (:final)
                            GROUP BY to_status""")
                    .param("from", from).param("to", to).param("final", FINAL.stream().map(Enum::name).toList())
                    .query((rs, i) -> deltas.put(rs.getString(1), rs.getLong(2))).list();
            // Optimistic on the watermark: a second instance doing the same range changes nothing.
            int moved = jdbc.sql("UPDATE rtp_tally SET tally = :to WHERE name = :n AND tally = :from")
                    .param("to", to).param("n", WATERMARK).param("from", from).update();
            if (moved == 0) {
                return 0L;
            }
            deltas.forEach((status, d) -> jdbc.sql("UPDATE rtp_tally SET tally = tally + :d WHERE name = :n")
                    .param("d", d).param("n", status).update());
            return deltas.values().stream().mapToLong(Long::longValue).sum();
        });
        return done == null ? 0 : done;
    }

    /** The current totals per final status. */
    public Map<RtpStatus, Long> totals() {
        Map<RtpStatus, Long> out = new EnumMap<>(RtpStatus.class);
        FINAL.forEach(s -> out.put(s, 0L));
        jdbc.sql("SELECT name, tally FROM rtp_tally WHERE name <> :n").param("n", WATERMARK)
                .query((rs, i) -> out.put(RtpStatus.valueOf(rs.getString(1)), rs.getLong(2))).list();
        return out;
    }

    /**
     * Rebuilds the totals by counting the rtp table once (a full scan: run it off-peak). Up to the current
     * MAX(status_history.id), so later changes are added by {@link #advance()} as usual.
     */
    public synchronized void recount() {
        tx.executeWithoutResult(s -> {
            long max = jdbc.sql("SELECT COALESCE(MAX(id), 0) FROM status_history").query(Long.class).single();
            Map<String, Long> counts = new java.util.HashMap<>();
            jdbc.sql("SELECT current_status, COUNT(*) FROM rtp WHERE current_status IN (:final) GROUP BY current_status")
                    .param("final", FINAL.stream().map(Enum::name).toList())
                    .query((rs, i) -> counts.put(rs.getString(1), rs.getLong(2))).list();
            FINAL.forEach(st -> jdbc.sql("UPDATE rtp_tally SET tally = :t WHERE name = :n")
                    .param("t", counts.getOrDefault(st.name(), 0L)).param("n", st.name()).update());
            jdbc.sql("UPDATE rtp_tally SET tally = :t WHERE name = :n").param("t", max).param("n", WATERMARK).update();
        });
        samples.clear();
    }

    /** After the database was emptied (local data reset). */
    public synchronized void reset() {
        jdbc.sql("UPDATE rtp_tally SET tally = 0").update();
        samples.clear();
    }
}
