package com.example.rtp.inspect;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Read-only queries behind the inspection API. Never writes. */
@Repository
class InspectStore {

    private final JdbcClient jdbc;

    InspectStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Map<String, Long> countBy(String sql) {
        Map<String, Long> out = new LinkedHashMap<>();
        jdbc.sql(sql).query((rs, i) -> out.put(rs.getString(1), rs.getLong(2))).list();
        return out;
    }

    long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    List<Map<String, Object>> rows(String sql, Map<String, ?> params) {
        var spec = jdbc.sql(sql);
        for (var e : params.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        return spec.query().listOfRows().stream().map(InspectStore::lowerKeys).toList();
    }

    Optional<Map<String, Object>> row(String sql, Map<String, ?> params) {
        List<Map<String, Object>> rows = rows(sql, params);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    Optional<String> text(String sql, Map<String, ?> params) {
        var spec = jdbc.sql(sql);
        for (var e : params.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        return spec.query(String.class).optional();
    }

    /**
     * 0/1 flag columns (ADR-0013). H2 and SQL Server return them as booleans, PostgreSQL (SMALLINT) and MySQL
     * (TINYINT) as numbers; the API always says true or false.
     */
    private static final java.util.Set<String> FLAGS = java.util.Set.of("complete", "reconciled", "reportDue", "paused");

    /** Column names in camelCase, timestamps as ISO strings, flags as booleans: the same JSON on every database. */
    private static Map<String, Object> lowerKeys(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        row.forEach((k, v) -> {
            String key = camel(k.toLowerCase());
            out.put(key, v instanceof java.sql.Timestamp ts ? ts.toLocalDateTime().toString() + "Z"
                    : v instanceof java.sql.Date d ? d.toLocalDate().toString()
                    : FLAGS.contains(key) && v instanceof Number num ? num.intValue() != 0 : v);
        });
        return out;
    }

    private static String camel(String snake) {
        StringBuilder sb = new StringBuilder();
        boolean up = false;
        for (char c : snake.toCharArray()) {
            if (c == '_') {
                up = true;
            } else {
                sb.append(up ? Character.toUpperCase(c) : c);
                up = false;
            }
        }
        return sb.toString();
    }
}
