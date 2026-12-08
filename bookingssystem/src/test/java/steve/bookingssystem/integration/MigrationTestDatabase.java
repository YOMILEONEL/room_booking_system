package steve.bookingssystem.integration;

import org.springframework.test.context.DynamicPropertyRegistry;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Set;

/**
 * Gemeinsame Hilfe fuer die Flyway-Postgres-Tests. Diese Tests LOESCHEN das Schema "public" der
 * Ziel-DB - deshalb zwei Schutzschalter VOR jeder Verbindung: nur localhost als Host und
 * ausdrueckliches Opt-in MIGRATION_TEST_ALLOW_DROP=true (sonst FAIL, kein stilles Skip).
 */
final class MigrationTestDatabase {

    private static final Set<String> ALLOWED_HOSTS = Set.of("localhost", "127.0.0.1", "::1");

    final String url = System.getenv("MIGRATION_TEST_DB_URL");
    final String user = System.getenv("MIGRATION_TEST_DB_USER");
    final String password = System.getenv("MIGRATION_TEST_DB_PASSWORD");

    /** Reads the env, runs both guards. Call before touching the database. */
    static MigrationTestDatabase fromEnvironment() {
        MigrationTestDatabase db = new MigrationTestDatabase();
        assertSafeToDrop(db.url, System.getenv("MIGRATION_TEST_ALLOW_DROP"));
        return db;
    }

    static void assertSafeToDrop(String jdbcUrl, String allowDrop) {
        String host = hostOf(jdbcUrl);
        if (!ALLOWED_HOSTS.contains(host)) {
            throw new IllegalStateException("MIGRATION_TEST_DB_URL zeigt auf Host '" + host
                    + "' - erlaubt sind nur localhost, 127.0.0.1 und ::1 (der Test loescht das Schema 'public').");
        }
        if (!"true".equals(allowDrop)) {
            throw new IllegalStateException("Der Test loescht das Schema 'public' der Ziel-DB. "
                    + "Zum Bestaetigen MIGRATION_TEST_ALLOW_DROP=true setzen.");
        }
    }

    /** Host of a jdbc:postgresql:// URL (lower-cased); multi-host URLs and anything unparsable are rejected. */
    static String hostOf(String jdbcUrl) {
        String prefix = "jdbc:postgresql://";
        if (jdbcUrl == null || !jdbcUrl.startsWith(prefix)) {
            throw new IllegalStateException("MIGRATION_TEST_DB_URL muss mit " + prefix + " beginnen");
        }
        String authority = jdbcUrl.substring(prefix.length());
        int end = authority.length();
        for (char c : new char[]{'/', '?'}) {
            int i = authority.indexOf(c);
            if (i >= 0 && i < end) {
                end = i;
            }
        }
        authority = authority.substring(0, end);
        if (authority.contains(",") || authority.contains("@")) {
            throw new IllegalStateException("MIGRATION_TEST_DB_URL: mehrere Hosts oder Userinfo nicht erlaubt");
        }
        String host;
        if (authority.startsWith("[")) {
            int close = authority.indexOf(']');
            if (close < 0) {
                throw new IllegalStateException("MIGRATION_TEST_DB_URL: ungueltige IPv6-Adresse");
            }
            host = authority.substring(1, close);
        } else {
            int colon = authority.indexOf(':');
            host = colon >= 0 ? authority.substring(0, colon) : authority;
        }
        return host.toLowerCase();
    }

    void resetSchema() throws Exception {
        try (Connection c = DriverManager.getConnection(url, user, password); Statement st = c.createStatement()) {
            st.execute("DROP SCHEMA public CASCADE");
            st.execute("CREATE SCHEMA public");
        }
    }

    /** Applies V1 by hand, i.e. a schema as ddl-auto=update left it, without any Flyway history. */
    void createSchemaWithoutHistory() throws Exception {
        resetSchema();
        String v1 = Files.readString(Path.of("src/main/resources/db/migration/V1__baseline_schema.sql"), StandardCharsets.UTF_8);
        try (Connection c = DriverManager.getConnection(url, user, password); Statement st = c.createStatement()) {
            st.execute(v1);
        }
    }

    /** Overrides everything application-test.yml (H2) sets that would break a real Postgres run. */
    void register(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> user);
        registry.add("spring.datasource.password", () -> password);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.properties.hibernate.dialect", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> "true");
    }
}
