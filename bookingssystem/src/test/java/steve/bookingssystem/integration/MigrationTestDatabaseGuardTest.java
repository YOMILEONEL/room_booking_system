package steve.bookingssystem.integration;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Pure unit test (no DB): the safety guard of the Postgres migration tests. */
class MigrationTestDatabaseGuardTest {

    @Test
    void localHosts_areAllowed() {
        for (String url : new String[]{
                "jdbc:postgresql://localhost:55432/bookingssystem",
                "jdbc:postgresql://127.0.0.1:5432/x?sslmode=disable",
                "jdbc:postgresql://[::1]:5432/x",
                "jdbc:postgresql://LOCALHOST/x"}) {
            assertThatCode(() -> MigrationTestDatabase.assertSafeToDrop(url, "true")).doesNotThrowAnyException();
        }
    }

    @Test
    void remoteHosts_areRejected() {
        for (String url : new String[]{
                "jdbc:postgresql://db.xyz.supabase.co:5432/postgres",
                "jdbc:postgresql://aws-0-eu.pooler.supabase.com:6543/postgres",
                "jdbc:postgresql://localhost.evil.com/x",
                "jdbc:postgresql://localhost,db.xyz.supabase.co/x",
                "jdbc:postgresql://localhost@db.xyz.supabase.co/x",
                "jdbc:mysql://localhost/x",
                ""}) {
            assertThatThrownBy(() -> MigrationTestDatabase.assertSafeToDrop(url, "true"))
                    .isInstanceOf(IllegalStateException.class);
        }
        assertThat(MigrationTestDatabase.hostOf("jdbc:postgresql://db.xyz.supabase.co:5432/postgres"))
                .isEqualTo("db.xyz.supabase.co");
    }

    @Test
    void missingOptIn_isRejectedEvenForLocalhost() {
        assertThatThrownBy(() -> MigrationTestDatabase.assertSafeToDrop("jdbc:postgresql://localhost:55432/x", null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("MIGRATION_TEST_ALLOW_DROP");
        assertThatThrownBy(() -> MigrationTestDatabase.assertSafeToDrop("jdbc:postgresql://localhost:55432/x", "yes"))
                .isInstanceOf(IllegalStateException.class);
    }
}
