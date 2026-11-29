package com.example.rtp.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class DatabaseUrlsTest {

    @Test
    void buildsEachVendorsUrlWithItsDefaultPort() {
        assertThat(DatabaseUrls.of("postgresql", "db.local", "", "rtp")).startsWith("jdbc:postgresql://db.local:5432/rtp?");
        assertThat(DatabaseUrls.of("MySQL", null, "3307", null)).startsWith("jdbc:mysql://localhost:3307/rtp?");
        assertThat(DatabaseUrls.of("sqlserver", "sql1", null, "rtp_test")).startsWith("jdbc:sqlserver://sql1:1433;databaseName=rtp_test;");
    }

    @Test
    void refusesWhatWouldBreakOutOfTheUrl() {
        assertThatThrownBy(() -> DatabaseUrls.of("postgresql", "h", "5432", "rtp?socketFactory=x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DatabaseUrls.of("mysql", "h/evil", "", "rtp")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DatabaseUrls.of("oracle", "h", "", "rtp")).isInstanceOf(IllegalArgumentException.class);
    }
}
