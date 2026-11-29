package com.example.rtp.shared;

import io.micrometer.core.instrument.Metrics;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;

/**
 * Per-statement timing for every SQL the service runs, and a classification of lock errors (deadlock, lock
 * timeout). Fed by {@link ObservedDataSource}; read by the workbench's Database tab. Statements are grouped by
 * their text, which carries named parameters rather than values, so the number of groups stays small.
 */
public final class QueryStats {

    public static final QueryStats INSTANCE = new QueryStats();

    public record Row(String sql, long count, double totalMs, double avgMs, double maxMs, long errors, long rows) {
    }

    private static final class Stat {
        final LongAdder count = new LongAdder();
        final LongAdder nanos = new LongAdder();
        final LongAccumulator max = new LongAccumulator(Math::max, 0);
        final LongAdder errors = new LongAdder();
        final LongAdder rows = new LongAdder();
    }

    private final Map<String, Stat> stats = new ConcurrentHashMap<>();
    private final AtomicLong since = new AtomicLong(System.currentTimeMillis());
    private volatile boolean enabled = true;

    private QueryStats() {
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    void record(String sql, long nanos, long rows, SQLException error) {
        if (error != null) {
            classify(error);
        }
        if (!enabled || sql == null) {
            return;
        }
        Stat s = stats.computeIfAbsent(normalise(sql), k -> new Stat());
        s.count.increment();
        s.nanos.add(nanos);
        s.max.accumulate(nanos);
        if (rows > 0) {
            s.rows.add(rows);
        }
        if (error != null) {
            s.errors.increment();
        }
    }

    public List<Row> top(String sort, int limit) {
        List<Row> rows = new ArrayList<>();
        stats.forEach((sql, s) -> {
            long c = s.count.sum();
            double total = s.nanos.sum() / 1e6;
            rows.add(new Row(sql, c, round(total), round(c == 0 ? 0 : total / c), round(s.max.get() / 1e6), s.errors.sum(), s.rows.sum()));
        });
        Comparator<Row> by = switch (sort == null ? "total" : sort) {
            case "count" -> Comparator.comparingLong(Row::count);
            case "max" -> Comparator.comparingDouble(Row::maxMs);
            case "avg" -> Comparator.comparingDouble(Row::avgMs);
            default -> Comparator.comparingDouble(Row::totalMs);
        };
        rows.sort(by.reversed());
        return rows.subList(0, Math.min(limit, rows.size()));
    }

    public long since() {
        return since.get();
    }

    public void reset() {
        stats.clear();
        since.set(System.currentTimeMillis());
    }

    /**
     * Deadlocks and lock timeouts, by the codes each database uses.
     * Deadlock: SQLState 40P01 (PostgreSQL), 40001 (SQL Server error 1205, MySQL 1213, H2 40001).
     * Lock timeout: 55P03 (PostgreSQL), SQL Server 1222, MySQL 1205 (lock wait timeout), H2 50200 / HYT00.
     */
    static void classify(SQLException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException s) {
                String state = s.getSQLState() == null ? "" : s.getSQLState();
                int code = s.getErrorCode();
                String kind = null;
                if (state.equals("40P01") || state.equals("40001")) {
                    kind = "deadlock";
                } else if (state.equals("55P03") || state.equals("HYT00") || code == 1222 || code == 50200 || code == 1205) {
                    kind = "lock_timeout";
                }
                if (kind != null) {
                    Metrics.counter("rtp.db.contention", "kind", kind).increment();
                    return;
                }
            }
        }
    }

    static String normalise(String sql) {
        String s = sql.replaceAll("\\s+", " ").trim();
        return s.length() > 400 ? s.substring(0, 400) + "…" : s;
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }
}
