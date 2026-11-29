package com.example.rtp.inspect;

import com.example.rtp.shared.QueryStats;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the database is doing, for the workbench's Database tab: the live schema (read through JDBC metadata, so
 * it works on every supported database), table sizes, the slowest statements, the connection pool, contention
 * counters, and Spring Batch's execution history. Read-only; off unless rtp.inspect.enabled=true.
 */
@RestController
@RequestMapping("/api/db")
@ConditionalOnProperty(name = "rtp.inspect.enabled", havingValue = "true")
class DbInsightController {

    private static final Set<String> SKIP = Set.of("flyway_schema_history");

    private final DataSource dataSource;
    private final JdbcClient jdbc;
    private final InspectStore store;

    DbInsightController(DataSource dataSource, JdbcClient jdbc, InspectStore store) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
        this.store = store;
    }

    /** Tables with columns, primary key, foreign keys, indexes and row counts. */
    @GetMapping("/schema")
    Map<String, Object> schema() throws SQLException {
        Connection c = DataSourceUtils.getConnection(dataSource);
        try {
            DatabaseMetaData md = c.getMetaData();
            String schema = c.getSchema();
            List<Map<String, Object>> tables = new ArrayList<>();
            try (ResultSet t = md.getTables(c.getCatalog(), schema, "%", new String[] {"TABLE"})) {
                while (t.next()) {
                    String name = t.getString("TABLE_NAME");
                    if (SKIP.contains(name.toLowerCase(Locale.ROOT))) {
                        continue;
                    }
                    tables.add(table(md, c.getCatalog(), schema, name));
                }
            }
            for (Map<String, Object> t : tables) {
                t.put("rows", jdbc.sql("SELECT COUNT(*) FROM " + t.get("name")).query(Long.class).single());
            }
            tables.sort((a, b) -> ((String) a.get("name")).compareToIgnoreCase((String) b.get("name")));
            return Map.of("database", md.getDatabaseProductName() + " " + md.getDatabaseProductVersion(),
                    "url", redact(md.getURL()), "schema", String.valueOf(schema), "tables", tables);
        } finally {
            DataSourceUtils.releaseConnection(c, dataSource);
        }
    }

    private static Map<String, Object> table(DatabaseMetaData md, String catalog, String schema, String name) throws SQLException {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("name", name);
        List<Map<String, Object>> columns = new ArrayList<>();
        try (ResultSet c = md.getColumns(catalog, schema, name, "%")) {
            while (c.next()) {
                columns.add(Map.of("name", c.getString("COLUMN_NAME"), "type", c.getString("TYPE_NAME"),
                        "size", c.getInt("COLUMN_SIZE"), "nullable", c.getInt("NULLABLE") == DatabaseMetaData.columnNullable));
            }
        }
        t.put("columns", columns);
        List<String> pk = new ArrayList<>();
        try (ResultSet k = md.getPrimaryKeys(catalog, schema, name)) {
            while (k.next()) {
                pk.add(k.getString("COLUMN_NAME"));
            }
        }
        t.put("primaryKey", pk);
        List<Map<String, Object>> fks = new ArrayList<>();
        try (ResultSet f = md.getImportedKeys(catalog, schema, name)) {
            while (f.next()) {
                fks.add(Map.of("column", f.getString("FKCOLUMN_NAME"), "refTable", f.getString("PKTABLE_NAME"),
                        "refColumn", f.getString("PKCOLUMN_NAME"), "name", String.valueOf(f.getString("FK_NAME"))));
            }
        }
        t.put("foreignKeys", fks);
        Map<String, Map<String, Object>> indexes = new LinkedHashMap<>();
        try (ResultSet i = md.getIndexInfo(catalog, schema, name, false, true)) {
            while (i.next()) {
                String idx = i.getString("INDEX_NAME");
                if (idx == null || i.getString("COLUMN_NAME") == null) {
                    continue;
                }
                indexes.computeIfAbsent(idx, k -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name", k);
                    m.put("unique", true);
                    m.put("columns", new ArrayList<String>());
                    return m;
                });
                Map<String, Object> m = indexes.get(idx);
                if (i.getBoolean("NON_UNIQUE")) {
                    m.put("unique", false);
                }
                @SuppressWarnings("unchecked")
                List<String> cols = (List<String>) m.get("columns");
                cols.add(i.getString("COLUMN_NAME"));
            }
        }
        t.put("indexes", new ArrayList<>(indexes.values()));
        return t;
    }

    /** The statements that cost the most since the last reset. sort: total, avg, max or count. */
    @GetMapping("/queries")
    Map<String, Object> queries(@RequestParam(defaultValue = "total") String sort, @RequestParam(defaultValue = "50") int limit) {
        return Map.of("since", QueryStats.INSTANCE.since(), "queries", QueryStats.INSTANCE.top(sort, Math.min(limit, 500)));
    }

    @DeleteMapping("/queries")
    Map<String, Object> resetQueries() {
        QueryStats.INSTANCE.reset();
        return Map.of("since", QueryStats.INSTANCE.since());
    }

    /** The Hikari pool right now: connections in use, idle, and threads waiting for one. */
    @GetMapping("/pool")
    Map<String, Object> pool() throws SQLException {
        Map<String, Object> p = new LinkedHashMap<>();
        if (dataSource.isWrapperFor(HikariDataSource.class)) {
            HikariDataSource h = dataSource.unwrap(HikariDataSource.class);
            HikariPoolMXBean mx = h.getHikariPoolMXBean();
            p.put("name", h.getPoolName());
            p.put("max", h.getMaximumPoolSize());
            p.put("minIdle", h.getMinimumIdle());
            p.put("connectionTimeoutMs", h.getConnectionTimeout());
            if (mx != null) {
                p.put("active", mx.getActiveConnections());
                p.put("idle", mx.getIdleConnections());
                p.put("total", mx.getTotalConnections());
                p.put("waiting", mx.getThreadsAwaitingConnection());
            }
        }
        return p;
    }

    /** Deadlocks, lock timeouts, optimistic-lock conflicts and concurrent reporters, since the service started. */
    @GetMapping("/contention")
    Map<String, Double> contention() {
        Map<String, Double> out = new LinkedHashMap<>();
        for (String kind : List.of("deadlock", "lock_timeout", "optimistic", "report_conflict", "transient")) {
            Counter c = Metrics.globalRegistry.find("rtp.db.contention").tag("kind", kind).counter();
            out.put(kind, c == null ? 0 : c.count());
        }
        return out;
    }

    /** Spring Batch job executions, newest first, with the step's chunk counters and the file each one loaded. */
    @GetMapping("/batch")
    List<Map<String, Object>> batch(@RequestParam(defaultValue = "30") int limit) {
        return store.rows("""
                SELECT e.JOB_EXECUTION_ID AS execution_id, i.JOB_NAME AS job_name, e.STATUS AS status, e.EXIT_CODE AS exit_code,
                       CAST(e.START_TIME AS VARCHAR(30)) AS started_local, CAST(e.END_TIME AS VARCHAR(30)) AS ended_local,
                       CAST(e.LAST_UPDATED AS VARCHAR(30)) AS updated_local,
                       p.PARAMETER_VALUE AS file_id, s.STEP_NAME AS step_name, s.STATUS AS step_status,
                       s.READ_COUNT AS read_count, s.WRITE_COUNT AS write_count, s.COMMIT_COUNT AS commit_count,
                       s.ROLLBACK_COUNT AS rollback_count, s.FILTER_COUNT AS filter_count,
                       s.READ_SKIP_COUNT + s.WRITE_SKIP_COUNT + s.PROCESS_SKIP_COUNT AS skip_count,
                       CASE WHEN f.paused_at IS NOT NULL THEN 1 ELSE 0 END AS paused, f.status AS file_status
                FROM BATCH_JOB_EXECUTION e
                JOIN BATCH_JOB_INSTANCE i ON i.JOB_INSTANCE_ID = e.JOB_INSTANCE_ID
                LEFT JOIN BATCH_JOB_EXECUTION_PARAMS p ON p.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID AND p.PARAMETER_NAME = 'fileId'
                LEFT JOIN BATCH_STEP_EXECUTION s ON s.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID
                LEFT JOIN inbound_file f ON CAST(f.id AS VARCHAR(20)) = p.PARAMETER_VALUE
                ORDER BY e.JOB_EXECUTION_ID DESC OFFSET 0 ROWS FETCH NEXT :limit ROWS ONLY""",
                Map.of("limit", Math.min(Math.max(limit, 1), 200)));
    }

    private static String redact(String url) {
        return url == null ? null : url.replaceAll("(?i)(password=)[^;&]*", "$1***");
    }
}
