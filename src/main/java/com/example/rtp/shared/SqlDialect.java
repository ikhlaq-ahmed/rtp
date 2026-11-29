package com.example.rtp.shared;

import java.util.Locale;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * The few SQL differences between the databases the service runs on. The code is written once, in the dialect
 * SQL Server, PostgreSQL and H2 share; for MySQL, statements are rewritten on the way to the driver
 * ({@link ObservedDataSource}).
 * <ul>
 *   <li>{@code OFFSET n ROWS FETCH NEXT m ROWS ONLY}: MySQL needs {@code LIMIT n, m}, which keeps the two values in the same order, so bound ? placeholders still line up.</li>
 *   <li>{@code CAST(x AS VARCHAR(n))}: MySQL casts to {@code CHAR(n)}.</li>
 * </ul>
 * Flags are stored as small integers everywhere and compared with 0 and 1, so no boolean literals are needed.
 */
public enum SqlDialect {
    SQLSERVER, POSTGRESQL, MYSQL, H2;

    private static final Pattern OFFSET_FETCH =
            Pattern.compile("OFFSET\\s+(\\S+)\\s+ROWS\\s+FETCH\\s+(?:NEXT|FIRST)\\s+(\\S+)\\s+ROWS\\s+ONLY", Pattern.CASE_INSENSITIVE);
    private static final Pattern CAST_VARCHAR = Pattern.compile("AS\\s+VARCHAR\\s*\\(", Pattern.CASE_INSENSITIVE);

    public static SqlDialect fromUrl(String jdbcUrl) {
        String url = jdbcUrl == null ? "" : jdbcUrl.toLowerCase(Locale.ROOT);
        if (url.startsWith("jdbc:mysql:") || url.startsWith("jdbc:mariadb:") || url.startsWith("jdbc:h2:") && url.contains("mode=mysql")) {
            return MYSQL;
        }
        if (url.startsWith("jdbc:postgresql:") || url.startsWith("jdbc:h2:") && url.contains("mode=postgresql")) {
            return POSTGRESQL;
        }
        if (url.startsWith("jdbc:sqlserver:")) {
            return SQLSERVER;
        }
        return H2;
    }

    /** Where this database's Flyway scripts live: one folder per database, kept in step by hand (ADR-0013). */
    public String migrationLocation() {
        return switch (this) {
            case POSTGRESQL -> "classpath:db/postgresql";
            case MYSQL -> "classpath:db/mysql";
            case SQLSERVER, H2 -> "classpath:db/migration";
        };
    }

    public UnaryOperator<String> rewriter() {
        if (this != MYSQL) {
            return UnaryOperator.identity();
        }
        return sql -> {
            String s = OFFSET_FETCH.matcher(sql).replaceAll("LIMIT $1, $2");
            return CAST_VARCHAR.matcher(s).replaceAll("AS CHAR(");
        };
    }
}
