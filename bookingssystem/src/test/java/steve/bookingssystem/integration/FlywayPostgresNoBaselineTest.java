package steve.bookingssystem.integration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Ohne baseline-on-migrate (Default false) darf eine nicht leere DB ohne Historie NICHT still als V1
 * uebernommen werden: Flyway bricht ab. Gleiche Voraussetzungen und Schutzschalter wie
 * FlywayPostgresMigrationTest (loescht das Schema "public" der Ziel-DB).
 */
@EnabledIfEnvironmentVariable(named = "MIGRATION_TEST_DB_URL", matches = ".+")
class FlywayPostgresNoBaselineTest {

    @Test
    void nonEmptyDatabaseWithoutHistory_failsWithoutBaselineFlag() throws Exception {
        MigrationTestDatabase db = MigrationTestDatabase.fromEnvironment();
        db.createSchemaWithoutHistory();

        Flyway flyway = Flyway.configure()
                .dataSource(db.url, db.user, db.password)
                .locations("classpath:db/migration")
                .baselineOnMigrate(false)
                .load();

        assertThatThrownBy(flyway::migrate)
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("non-empty");
    }
}
