# Flyway-Migrationen (PostgreSQL)

Die Datenbank ist PostgreSQL (Supabase). Flyway ist aktiv (`spring.flyway.enabled=true`),
Hibernate prueft das Schema nur (`ddl-auto=validate`) und aendert es nie selbst.

## Dateien

- `V1__baseline_schema.sql`: Schema aller Entities vor Task 009, per Hibernate-Schema-Export
  (`PostgreSQLDialect`) erzeugt und bereinigt.
- `V2__add_duplicate_payments.sql`: Tabelle `duplicate_payments` und `payments.paid_stripe_session_id`.
- `V3__add_customer_bound_discount_codes.sql`: `discount_codes.customer_id`, `consumed_at`,
  `consumed_by_booking_id` (alle nullable, FK auf `users` mit `ON DELETE CASCADE`, FK auf `booking` mit `ON DELETE SET NULL`).
- Neue Migrationen ab `V4__beschreibung.sql`. Bestehende Dateien nie aendern.

## Leere Datenbank

Flyway fuehrt V1, V2 und V3 der Reihe nach aus.

## Erster Start auf der bestehenden Supabase-DB (ohne `flyway_schema_history`)

Das Schema stammt aus dem frueheren `ddl-auto=update`. `spring.flyway.baseline-on-migrate` ist
standardmaessig `false` (`SPRING_FLYWAY_BASELINE_ON_MIGRATE`), damit eine fremde, nicht leere DB
nicht still als V1 uebernommen wird. Nur fuer diesen einen Start einschalten (PowerShell, Repo-Wurzel):

```
$env:SPRING_FLYWAY_BASELINE_ON_MIGRATE="true"; docker compose up -d --build backend
```

Danach `Remove-Item Env:SPRING_FLYWAY_BASELINE_ON_MIGRATE`. Im Log pruefen:
"Successfully baselined schema with version: 1" und "Successfully applied 2 migrations" (V2, V3).
V1 wird dabei nur als Baseline markiert, nicht ausgefuehrt. Spaetere Starts laufen ohne das Flag.
`validate` schlaegt fehl, wenn das bestehende Schema von den Entities abweicht - vorher einen
Supabase-Branch/Backup anlegen.

Vor dem Start beachten:

- V2 braucht auf `payments` kurz ein ACCESS EXCLUSIVE Lock (`ADD COLUMN` nullable ohne Default ist
  nur eine Metadaten-Aenderung). Bei geringer Last starten.
- Flyway ueber die direkte Verbindung oder den Session-Pooler (Port 5432) laufen lassen, NICHT ueber
  den Transaction-Pooler (Port 6543): der stoert Flyways Advisory-Lock und Session-State. Bitte
  `SPRING_DATASOURCE_URL` in `bookingssystem/.env` pruefen (die Datei wurde hier nicht gelesen) -
  steht dort Port 6543 oder `pooler.supabase.com:6543`, auf 5432 umstellen.

## Bekannte Abweichungen der bestehenden DB gegenueber V1

Fuer Hibernate-`validate` unkritisch, V1 folgt bewusst den Entities (gilt fuer neue DBs):

- `users.email`: in der bestehenden DB kein Unique-Constraint (nur PK), V1 hat `UNIQUE`. Nachziehen
  erst nach Pruefung auf doppelte E-Mails, als eigener Task - nicht Teil von V2.
- `users.role`: in der bestehenden DB kein CHECK-Constraint, V1 hat `CHECK (role IN ('ADMIN','MEMBER'))`.
- FK-/UK-Namen: in der bestehenden DB Hibernate-Hashes, in V1 sprechende Namen.
- `room.active` hat in beiden `DEFAULT true`.

## Notfall-Rueckfall

In der Root-`.env` (docker-compose) bzw. als Umgebungsvariablen:

```
SPRING_FLYWAY_ENABLED=false
SPRING_JPA_HIBERNATE_DDL_AUTO=update
```

Dann verwaltet wieder Hibernate das Schema (wie frueher).

## Test gegen eine echte Postgres

`FlywayPostgres*Test` laufen nur mit `MIGRATION_TEST_DB_URL` (+ `_USER`, `_PASSWORD`) und loeschen
das Schema `public` der Ziel-DB (`DROP SCHEMA public CASCADE`). Schutz vor Fehlbedienung
(`MigrationTestDatabase`): erlaubt ist nur der Host `localhost`, `127.0.0.1` oder `::1`, und
`MIGRATION_TEST_ALLOW_DROP=true` ist Pflicht - sonst schlagen die Tests fehl, bevor eine Verbindung
aufgebaut wird. Niemals gegen die echte Datenbank richten.

```
docker run -d --rm --name flyway-test-pg -e POSTGRES_PASSWORD=test -e POSTGRES_DB=bookingssystem -p 55432:5432 postgres:16-alpine
MIGRATION_TEST_DB_URL=jdbc:postgresql://localhost:55432/bookingssystem MIGRATION_TEST_DB_USER=postgres   MIGRATION_TEST_DB_PASSWORD=test MIGRATION_TEST_ALLOW_DROP=true   ./bookingssystem/mvnw -f bookingssystem/pom.xml -q test -Dspring.profiles.active=test -Dtest='FlywayPostgres*Test'
docker stop flyway-test-pg
```

Faelle: leere DB (V1-V3), bestehende DB mit `baseline-on-migrate=true` (V1 = Baseline, V2+V3 laufen) und
bestehende DB ohne das Flag (Flyway bricht ab statt still zu baselinen).
