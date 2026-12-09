package steve.bookingssystem.integration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Bestehende DB ohne flyway_schema_history (Schema wie von ddl-auto=update hinterlassen) und mit
 * ausdruecklich gesetztem baseline-on-migrate=true: V1 wird nur als Baseline markiert, V2 laeuft,
 * Hibernate "validate" bleibt gruen. Gleiche Voraussetzungen und Schutzschalter wie
 * FlywayPostgresMigrationTest (loescht das Schema "public" der Ziel-DB).
 */
@SpringBootTest(properties = {
        "spring.flyway.enabled=true",
        "spring.flyway.baseline-on-migrate=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "security.jwt.secret=migration-test-secret-migration-test-secret-migration-test-secret-1234"
})
@EnabledIfEnvironmentVariable(named = "MIGRATION_TEST_DB_URL", matches = ".+")
class FlywayPostgresBaselineTest {

    @Autowired
    private Flyway flyway;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws Exception {
        MigrationTestDatabase db = MigrationTestDatabase.fromEnvironment();
        db.createSchemaWithoutHistory();
        db.register(registry);
    }

    @Test
    void existingDatabaseWithoutHistory_baselinesV1_thenRunsV2AndV3() {
        MigrationInfo[] applied = flyway.info().applied();
        assertThat(applied).extracting(i -> i.getVersion().toString()).containsExactly("1", "2", "3");
        assertThat(applied[0].getState()).isEqualTo(MigrationState.BASELINE);
        assertThat(applied[1].getState()).isEqualTo(MigrationState.SUCCESS);
        assertThat(applied[2].getState()).isEqualTo(MigrationState.SUCCESS);
    }
}
