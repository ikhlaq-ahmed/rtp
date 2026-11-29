package com.example.rtp.shared;

import java.util.Locale;

/** JDBC URLs for the databases the service supports (ADR-0013), from the few settings a person fills in. */
public final class DatabaseUrls {

    private DatabaseUrls() {
    }

    public static int defaultPort(String vendor) {
        return switch (normalise(vendor)) {
            case "postgresql" -> 5432;
            case "mysql" -> 3306;
            case "sqlserver" -> 1433;
            default -> 0;
        };
    }

    /** vendor: postgresql, mysql or sqlserver. A blank port means the vendor's default. */
    public static String of(String vendor, String host, String port, String database) {
        String v = normalise(vendor);
        String h = host == null || host.isBlank() ? "localhost" : host.trim();
        String p = port == null || port.isBlank() ? String.valueOf(defaultPort(v)) : port.trim();
        String d = database == null || database.isBlank() ? "rtp" : database.trim();
        if (!h.matches("[A-Za-z0-9._\\-\\[\\]:]+") || !p.matches("\\d{1,5}") || !d.matches("[A-Za-z0-9_\\-]+")) {
            throw new IllegalArgumentException("Host, port or database name contains characters a JDBC URL cannot take");
        }
        return switch (v) {
            case "postgresql" -> "jdbc:postgresql://%s:%s/%s?reWriteBatchedInserts=true".formatted(h, p, d);
            case "mysql" -> "jdbc:mysql://%s:%s/%s?useUnicode=true&characterEncoding=utf8&connectionTimeZone=UTC&rewriteBatchedStatements=true"
                    .formatted(h, p, d);
            case "sqlserver" -> "jdbc:sqlserver://%s:%s;databaseName=%s;encrypt=true;trustServerCertificate=true".formatted(h, p, d);
            default -> throw new IllegalArgumentException("The database must be postgresql, mysql or sqlserver, not " + vendor);
        };
    }

    private static String normalise(String vendor) {
        return vendor == null ? "" : vendor.trim().toLowerCase(Locale.ROOT);
    }
}
