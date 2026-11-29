package com.example.rtp.shared;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Puts {@link ObservedDataSource} in front of the pool (statement timing, lock-error counts, dialect rewriting)
 * and points Flyway at the scripts for the database the URL names (ADR-0013).
 */
@Configuration(proxyBeanMethods = false)
class DataSourceConfig {

    @Bean
    static BeanPostProcessor observedDataSource() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String name) {
                if (bean instanceof DataSource ds && !(bean instanceof ObservedDataSource) && name.equals("dataSource")) {
                    return new ObservedDataSource(ds, SqlDialect.fromUrl(url(ds)).rewriter());
                }
                return bean;
            }
        };
    }

    /** rtp.db.migration-location overrides the choice; empty means "follow the URL". */
    @Bean
    FlywayConfigurationCustomizer migrationsForThisDatabase(DataSource dataSource,
            @Value("${rtp.db.migration-location:}") String override) {
        return config -> config.locations(override.isBlank()
                ? new String[] {SqlDialect.fromUrl(url(dataSource)).migrationLocation()} : override.split("\\s*,\\s*"));
    }

    private static String url(DataSource ds) {
        try {
            return ds.isWrapperFor(HikariDataSource.class) ? ds.unwrap(HikariDataSource.class).getJdbcUrl() : null;
        } catch (SQLException e) {
            return null;
        }
    }
}
