package com.example.rtp.inspect;

import org.springframework.test.context.TestPropertySource;

/**
 * The whole flow, from file to Status Report, on the PostgreSQL scripts (db/postgresql) and with the Java SQL
 * as PostgreSQL receives it. H2's PostgreSQL mode stands in for the server here; -Pit-real covers the real one.
 */
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:rtp-pg;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class PostgresqlSchemaTest extends InspectControllerTest {
}
