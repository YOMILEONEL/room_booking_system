package steve.bookingssystem.integration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Migrationstest gegen eine ECHTE, leere Wegwerf-Postgres (kein Testcontainers). Laeuft nur, wenn
 * MIGRATION_TEST_DB_URL gesetzt ist (plus MIGRATION_TEST_DB_USER / MIGRATION_TEST_DB_PASSWORD) -
 * sonst wird er uebersprungen. ACHTUNG: Das Schema "public" der Ziel-DB wird GELOESCHT. Schutz
 * (MigrationTestDatabase): nur Host localhost/127.0.0.1/::1 und zwingend MIGRATION_TEST_ALLOW_DROP=true,
 * sonst schlaegt der Test fehl, bevor eine Verbindung aufgebaut wird. Siehe db/migration/README.md.
 */
@SpringBootTest(properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "security.jwt.secret=migration-test-secret-migration-test-secret-migration-test-secret-1234"
})
@EnabledIfEnvironmentVariable(named = "MIGRATION_TEST_DB_URL", matches = ".+")
class FlywayPostgresMigrationTest {

    @Autowired
    private Flyway flyway;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws Exception {
        MigrationTestDatabase db = MigrationTestDatabase.fromEnvironment();
        db.resetSchema();
        db.register(registry);
    }

    @Test
    void emptyDatabase_runsV1ToV3_andHibernateValidates() {
        assertThat(flyway.info().applied()).extracting(MigrationInfo::getVersion)
                .extracting(Object::toString).containsExactly("1", "2", "3");
        assertThat(flyway.info().applied()).extracting(MigrationInfo::getState)
                .containsOnly(MigrationState.SUCCESS);
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from information_schema.tables where table_schema='public' and table_name='duplicate_payments'",
                Integer.class)).isEqualTo(1);
    }
}
