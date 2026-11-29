package com.example.rtp.inspect;

import org.springframework.test.context.TestPropertySource;

/**
 * The whole flow on the MySQL scripts (db/mysql), with statements rewritten for MySQL (SqlDialect). H2's MySQL
 * mode stands in for the server; it is more forgiving than MySQL 8, so this proves the SQL shape, not every type.
 */
@TestPropertySource(properties = {"spring.datasource.url=jdbc:h2:mem:rtp-my;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "rtp.db.migration-location=classpath:db/mysql,classpath:db/h2-batch-sequences"})
class MysqlSchemaTest extends InspectControllerTest {
}
