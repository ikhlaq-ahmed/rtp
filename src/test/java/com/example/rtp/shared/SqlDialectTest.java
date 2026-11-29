package com.example.rtp.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SqlDialectTest {

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            "jdbc:postgresql://localhost:5432/rtp, POSTGRESQL",
            "jdbc:mysql://localhost:3306/rtp, MYSQL",
            "jdbc:sqlserver://localhost:1433;databaseName=rtp, SQLSERVER",
            "jdbc:h2:mem:rtp;MODE=MSSQLServer, H2",
            "jdbc:h2:mem:rtp;MODE=MySQL, MYSQL",
            "jdbc:h2:mem:rtp;MODE=PostgreSQL, POSTGRESQL"})
    void knowsTheDatabaseFromItsUrl(String url, SqlDialect dialect) {
        assertThat(SqlDialect.fromUrl(url)).isEqualTo(dialect);
    }

    @ParameterizedTest
    @CsvSource({"jdbc:sqlserver://h;databaseName=rtp, classpath:db/migration", "jdbc:h2:mem:rtp;MODE=MSSQLServer, classpath:db/migration",
            "jdbc:postgresql://localhost/rtp, classpath:db/postgresql", "jdbc:mysql://localhost/rtp, classpath:db/mysql"})
    void eachDatabaseHasItsOwnMigrations(String url, String location) {
        assertThat(SqlDialect.fromUrl(url).migrationLocation()).isEqualTo(location);
    }

    @Test
    void mysqlGetsLimitInsteadOfOffsetFetchAndCharCasts() {
        // The rewrite sees JDBC placeholders, bound by position: offset first, then count. LIMIT n, m keeps that order.
        String sql = "SELECT id FROM t ORDER BY id OFFSET ? ROWS FETCH NEXT ? ROWS ONLY";
        assertThat(SqlDialect.MYSQL.rewriter().apply(sql)).isEqualTo("SELECT id FROM t ORDER BY id LIMIT ?, ?");
        assertThat(SqlDialect.MYSQL.rewriter().apply("SELECT CAST(f.id AS VARCHAR(20))")).isEqualTo("SELECT CAST(f.id AS CHAR(20))");
        assertThat(SqlDialect.MYSQL.rewriter().apply("SELECT k FROM t ORDER BY k OFFSET 0 ROWS FETCH NEXT 5000 ROWS ONLY"))
                .isEqualTo("SELECT k FROM t ORDER BY k LIMIT 0, 5000");
    }

    @Test
    void otherDatabasesRunTheSqlAsWritten() {
        String sql = "SELECT id FROM t ORDER BY id OFFSET 0 ROWS FETCH NEXT 10 ROWS ONLY";
        assertThat(SqlDialect.POSTGRESQL.rewriter().apply(sql)).isEqualTo(sql);
        assertThat(SqlDialect.SQLSERVER.rewriter().apply(sql)).isEqualTo(sql);
    }

    @Test
    void groupsStatementsByTextAndCountsLockErrors() {
        QueryStats stats = QueryStats.INSTANCE;
        stats.reset();
        stats.record("SELECT  1\n FROM t", 2_000_000, 1, null);
        stats.record("SELECT 1 FROM t", 4_000_000, 1, new SQLException("deadlock", "40P01"));

        assertThat(stats.top("total", 10)).singleElement().satisfies(r -> {
            assertThat(r.sql()).isEqualTo("SELECT 1 FROM t");
            assertThat(r.count()).isEqualTo(2);
            assertThat(r.maxMs()).isEqualTo(4.0);
            assertThat(r.errors()).isEqualTo(1);
        });
    }
}
