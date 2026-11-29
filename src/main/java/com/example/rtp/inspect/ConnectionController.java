package com.example.rtp.inspect;

import com.example.rtp.shared.DatabaseUrls;
import com.example.rtp.shared.SqlDialect;
import jakarta.jms.ConnectionFactory;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * For the workbench's Control tab: what the service is connected to, and a test of a database it is not connected
 * to yet (so a typo shows before the service restarts on it). Local only (rtp.ops.connection-test-enabled): it
 * opens connections to whatever it is given.
 */
@RestController
@RequestMapping("/api/ops/connections")
@ConditionalOnProperty(name = "rtp.ops.connection-test-enabled", havingValue = "true")
class ConnectionController {

    private final DataSource dataSource;
    private final ConnectionFactory connectionFactory;
    private final Map<String, String> queues;

    ConnectionController(DataSource dataSource, ConnectionFactory connectionFactory,
                         @Value("${rtp.payment.queue}") String pain001, @Value("${rtp.outcome.queue}") String pain002,
                         @Value("${rtp.outcome.dlq-l1}") String dlq1, @Value("${rtp.outcome.dlq-l2}") String dlq2) {
        this.dataSource = dataSource;
        this.connectionFactory = connectionFactory;
        this.queues = Map.of("pain001", pain001, "pain002", pain002, "dlqL1", dlq1, "dlqL2", dlq2);
    }

    @GetMapping
    Map<String, Object> current() throws SQLException {
        Map<String, Object> db = new LinkedHashMap<>();
        try (Connection c = dataSource.getConnection()) {
            DatabaseMetaData md = c.getMetaData();
            db.put("product", md.getDatabaseProductName() + " " + md.getDatabaseProductVersion());
            db.put("url", redact(md.getURL()));
            db.put("user", md.getUserName());
            db.put("migrations", SqlDialect.fromUrl(md.getURL()).migrationLocation());
            db.put("schemaVersion", schemaVersion(c));
        }
        ConnectionFactory target = connectionFactory;
        while (target instanceof org.springframework.jms.connection.SingleConnectionFactory s && s.getTargetConnectionFactory() != null) {
            target = s.getTargetConnectionFactory();
        }
        String cf = target.getClass().getName();
        return Map.of("database", db, "messaging", Map.of(
                "transport", cf.contains("ibm") ? "IBM MQ" : cf.contains("artemis") ? "Embedded Artemis" : cf,
                "connectionFactory", cf, "queues", queues));
    }

    record DatabaseTest(String vendor, String host, String port, String name, String user, String password) {
    }

    /** Opens one connection with these settings (5 s timeout) and says what is there. Never echoes the password. */
    @PostMapping("/test-database")
    Map<String, Object> testDatabase(@RequestBody DatabaseTest t) {
        Map<String, Object> out = new LinkedHashMap<>();
        String url;
        try {
            url = DatabaseUrls.of(t.vendor(), t.host(), t.port(), t.name());
        } catch (IllegalArgumentException e) {
            return Map.of("ok", false, "error", e.getMessage());
        }
        out.put("url", url);
        Properties p = new Properties();
        p.setProperty("user", t.user() == null ? "" : t.user());
        p.setProperty("password", t.password() == null ? "" : t.password());
        // 5 s to connect. PostgreSQL and SQL Server count seconds, MySQL milliseconds.
        p.setProperty("loginTimeout", "5");
        p.setProperty("connectTimeout", url.startsWith("jdbc:mysql:") ? "5000" : "5");
        try (Connection c = DriverManager.getConnection(url, p)) {
            DatabaseMetaData md = c.getMetaData();
            out.put("ok", true);
            out.put("product", md.getDatabaseProductName() + " " + md.getDatabaseProductVersion());
            out.put("migrations", SqlDialect.fromUrl(url).migrationLocation());
            Object version = schemaVersion(c);
            out.put("schemaVersion", version);
            out.put("note", version == null ? "Connected. The database has no RTP tables yet: Flyway creates them when the service starts on it."
                    : "Connected. RTP tables at schema version " + version + "; Flyway brings them up to date on start.");
        } catch (SQLException e) {
            out.put("ok", false);
            out.put("error", explain(e, t));
        }
        return out;
    }

    private static Object schemaVersion(Connection c) {
        try (ResultSet rs = c.createStatement().executeQuery(
                "SELECT MAX(version) FROM flyway_schema_history WHERE success = " + (isPostgres(c) ? "TRUE" : "1"))) {
            return rs.next() ? rs.getString(1) : null;
        } catch (SQLException e) {
            return null;
        }
    }

    private static boolean isPostgres(Connection c) {
        try {
            return c.getMetaData().getDatabaseProductName().toLowerCase().contains("postgres");
        } catch (SQLException e) {
            return false;
        }
    }

    private static String explain(SQLException e, DatabaseTest t) {
        String m = String.valueOf(e.getMessage());
        if (t.password() != null && !t.password().isEmpty()) {
            m = m.replace(t.password(), "***");
        }
        String state = String.valueOf(e.getSQLState());
        String hint = state.startsWith("28") ? " Check the user and password."
                : state.equals("3D000") || m.contains("Unknown database") || m.contains("Cannot open database")
                        ? " The server is there but the database is not: create it first (e.g. CREATE DATABASE " + t.name() + ")."
                : state.startsWith("08") ? " Is the server running, and is the host and port right?" : "";
        return m + hint;
    }

    private static String redact(String url) {
        return url == null ? null : url.replaceAll("(?i)(password=)[^;&]*", "$1***");
    }
}
