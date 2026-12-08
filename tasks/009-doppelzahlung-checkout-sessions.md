# Doppelzahlung durch mehrere Stripe-Checkout-Sessions verhindern

## Problem
Jeder Klick auf "Jetzt bezahlen" legt eine **neue** Stripe-Checkout-Session für dieselbe Zahlung an. Eine ältere,
noch offene Session bleibt dabei gültig (bei Stripe standardmäßig 24 Stunden). Öffnet ein Kunde die Bezahlung
zweimal, z. B. in zwei Tabs, auf Zahlungsseite und Profil (nach Task 008) oder nach einem Zurück-Klick, kann er
**beide Sessions bezahlen**:
- Der erste Webhook setzt die Zahlung auf `PAID`.
- Der zweite Webhook wird als "Duplikat" ignoriert (`payment already PAID … ignoring`, nur DEBUG-Log).
- Das Geld der zweiten Zahlung ist bei Stripe eingegangen, in der App aber nirgends sichtbar. Niemand bemerkt die
  Doppelzahlung.

## Ziel
Für eine Zahlung gibt es höchstens **eine offene Checkout-Session**. Ein erneuter Klick auf "Jetzt bezahlen" führt
auf dieselbe Session statt eine neue anzulegen. Falls trotzdem einmal eine zweite Session bezahlt wird, wird das
deutlich geloggt, damit der Betrieb es im Stripe-Dashboard erstatten kann.

## Ausgangslage (geprüft)
- `payment/model/Payment.java`: `stripeCheckoutSessionId` (`VARCHAR(255)`, nullable) existiert schon. Laut Kommentar
  nur "Traceability", es wird nirgends gelesen. Weitere Felder: `status` (`PENDING`/`PAID`), `amount`, `paidAt`.
- `StripeServiceImpl.createCheckoutSessionUrl(paymentId)`:
  - prüft Besitzer bzw. Admin und `PAID` (dann `IllegalStateException`, wird zu 409)
  - legt **immer** eine neue Session an (`client.v1().checkout().sessions().create(params)`) und überschreibt danach
    `stripeCheckoutSessionId`
  - nicht `@Transactional`, kein Lock: Zwei gleichzeitige Aufrufe legen zwei Sessions an
  - kein `expires_at`, also Stripe-Standard von 24 Stunden
- `StripeServiceImpl.handleWebhookEvent`: findet die Zahlung über `client_reference_id`. Ist sie schon `PAID`, wird
  das Event mit DEBUG-Log ignoriert, ohne zu prüfen, ob es dieselbe oder eine **andere** Session ist.
- `PaymentServiceImpl.markPaid(payment)`: `@Transactional`, setzt `PAID` und `paidAt`, erzeugt die Rechnung. Wirft
  `IllegalStateException`, wenn schon `PAID`.
- Es gibt keine Tests für `StripeServiceImpl` (`StripeClient` wird im Service direkt erzeugt).
- Refunds sind nicht implementiert (`docs/stripe-payments.md`, "Bekannte Grenzen").

## Backend
- **Offene Session wiederverwenden** in `createCheckoutSessionUrl`:
  - Ist `stripeCheckoutSessionId` gesetzt, die Session bei Stripe abrufen (`sessions().retrieve(id)`).
    - Status `open`: deren `url` zurückgeben, **keine** neue Session anlegen.
    - Status `complete`: Die Zahlung ist bei Stripe abgeschlossen, der Webhook aber noch nicht verarbeitet. 409 mit
      klarer Meldung ("Zahlung wird gerade bestätigt"), keine neue Session.
    - Status `expired` oder Session nicht abrufbar: neue Session anlegen wie heute.
  - Ein Fehler beim Abrufen (z. B. Session gelöscht, Netzwerk) darf das Bezahlen nicht blockieren: loggen und eine
    neue Session anlegen.
- **Kürzere Gültigkeit:** `expires_at` beim Anlegen setzen, damit verlassene Sessions schneller verfallen (siehe
  Entscheidung 1). Stripe erlaubt 30 Minuten bis 24 Stunden.
- **Gleichzeitige Aufrufe:** Den Ablauf "Session prüfen bzw. anlegen und ID speichern" pro Zahlung serialisieren,
  z. B. mit `@Transactional` und Pessimistic Write Lock auf die `Payment`-Zeile (neue Repository-Methode
  `findByIdForUpdate`). Zwei parallele Klicks ergeben dann genau eine Session.
- **Webhook:** Ist die Zahlung bereits `PAID`:
  - gleiche Session-ID wie `stripeCheckoutSessionId`: echtes Duplikat (at-least-once), weiter DEBUG und ignorieren
  - **andere** Session-ID: `WARN` mit Zahlungs-ID, Session-ID, Event-ID und Betrag ("mögliche Doppelzahlung, im
    Stripe-Dashboard prüfen und erstatten"). Weiterhin 200 an Stripe, keine Statusänderung.
  - Damit der Vergleich stimmt: Beim erfolgreichen Webhook `stripeCheckoutSessionId` auf die **bezahlte** Session
    setzen, bevor `markPaid` aufgerufen wird.
- Kommentar an `stripeCheckoutSessionId` in `Payment.java` anpassen: Das Feld wird jetzt für die Wiederverwendung und
  die Duplikat-Erkennung gelesen.
- `@Operation`/`@ApiResponses` von `POST /payment/{id}/checkout-session` ergänzen: 409 auch für "Zahlung wird
  gerade bestätigt". Antwort bleibt `{ url }`, das Frontend merkt von der Wiederverwendung nichts.
- **Testbarkeit:** Den Zugriff auf Stripe hinter eine kleine Schnittstelle legen (z. B. `StripeGateway` mit
  `createSession`, `retrieveSession`), die in Tests gemockt wird. `StripeServiceImpl` bekommt sie per Injection
  statt `new StripeClient(...)`.
- Tests (Service, mit gemocktem Gateway):
  - keine gespeicherte Session → neue Session, ID gespeichert
  - gespeicherte Session `open` → gleiche URL, `createSession` nicht aufgerufen
  - gespeicherte Session `expired` → neue Session, neue ID gespeichert
  - gespeicherte Session `complete` → 409, keine neue Session
  - Abruf wirft Fehler → neue Session
  - `expires_at` ist gesetzt
  - Webhook: Duplikat derselben Session ignoriert; andere Session bei `PAID` → WARN, Status unverändert; erste
    erfolgreiche Session → `PAID`, `stripeCheckoutSessionId` = bezahlte Session
  - Integration: zwei parallele Aufrufe für dieselbe Zahlung → `createSession` genau einmal
- `docs/stripe-payments.md`: Abschnitt zur Wiederverwendung der Session und zum WARN-Log bei Doppelzahlung.

## Frontend
- Keine Änderung nötig. Die 409-Meldung "Zahlung wird gerade bestätigt" wird über das bestehende
  `extractErrorMessage` angezeigt (Profil `BookingTable.tsx` und Zahlungsseite aus Task 008).

## Akzeptanzkriterien
- [ ] Zweimal "Jetzt bezahlen" für dieselbe Buchung (zwei Tabs) öffnet beide Male **dieselbe** Stripe-Session.
      Nach Bezahlung in einem Tab zeigt der andere Tab bei Stripe "bereits bezahlt".
- [ ] Nach Ablauf der Session wird beim nächsten Klick eine neue Session angelegt.
- [ ] Ist die Zahlung bei Stripe abgeschlossen, aber noch nicht `PAID`, liefert ein erneuter Klick 409 mit
      verständlicher Meldung.
- [ ] Zwei gleichzeitige Anfragen erzeugen genau eine Session.
- [ ] Wird trotzdem eine zweite Session bezahlt, steht ein WARN im Backend-Log (sichtbar in Loki/Grafana) mit allen
      Daten, die für eine Erstattung nötig sind.
- [ ] Webhook-Signaturprüfung und `markPaid` verhalten sich sonst unverändert.
- [ ] Backend-Tests, Typecheck und Build grün; keine neuen Lint-Errors.
- [ ] Manuell mit `stripe listen` geprüft: zwei Tabs, abgelaufene Session (z. B. im Stripe-Dashboard manuell
      ablaufen lassen), normaler Bezahlvorgang.

## Entscheidungen (vom User getroffen, 2026-12-03)
1. **Gültigkeit einer Session: 30 Minuten** (`expires_at`, Stripe-Minimum).
2. **Keine automatische Erstattung.** WARN-Log, Erstattung von Hand im Stripe-Dashboard.
3. **Doppelzahlungen werden zusätzlich in der DB gespeichert und im Admin-Bereich angezeigt** (siehe Abschnitt
   "Admin-Ansicht Doppelzahlungen"). Dafür ist eine neue Migration nötig.

## Admin-Ansicht Doppelzahlungen (aus Entscheidung 3)
- Neue Tabelle `duplicate_payments` (Migration `V8__add_duplicate_payments.sql`): Zahlung, Stripe-Session-ID
  (unique, damit eine erneute Webhook-Zustellung keinen zweiten Eintrag erzeugt), Stripe-PaymentIntent-ID, Event-ID,
  Betrag laut Stripe, Zeitpunkt der Erkennung, Zeitpunkt "erledigt" (nullable).
- Der Webhook legt den Eintrag an, wenn eine **andere** Session für eine bereits `PAID` Zahlung bezahlt wurde.
- `GET /payment/duplicates` (nur Admin): alle Einträge, neueste zuerst, mit Kunde, Raum, Buchung und Stripe-IDs.
- `PUT /payment/duplicates/{id}/resolve` (nur Admin): als erledigt (erstattet) markieren, idempotent.
- Frontend: neue Admin-Seite "Doppelzahlungen" mit Eintrag in der Admin-Sidebar, Filter Offen/Alle, Button
  "Als erstattet markieren".

## Flyway aktivieren (vom User nachträglich aufgenommen, 2026-12-03)
Geprüfter Ist-Stand: Die echte Datenbank ist **PostgreSQL (Supabase, Projekt "spacio", Branch main/PRODUCTION)**,
ID-Spalten `uuid`, **keine** `flyway_schema_history`. Die bisherigen Migrationen V2–V8 sind MySQL-Syntax und wurden
nie auf dieser DB ausgeführt; im `pom.xml` ist nur `flyway-mysql`, kein Postgres-Modul.
- `V1__baseline_schema.sql`: komplettes Schema in PostgreSQL, aus den Entities erzeugt (ohne die Änderungen dieser
  Task). Alte MySQL-Migrationen V2–V8 entfernen.
- `V2__add_duplicate_payments.sql` (PostgreSQL): Tabelle `duplicate_payments` + Spalte `payments.paid_stripe_session_id`.
- `flyway-mysql` → `flyway-database-postgresql`; Standard-URL auf PostgreSQL; `docker-compose.yml`: Flyway an,
  `ddl-auto=validate`.
- Bestehende DB: `baseline-on-migrate` übernimmt sie als V1 (nichts wird verändert), danach läuft nur V2.
- Vorabtest gegen eine Wegwerf-Postgres in Docker (V1+V2 + Hibernate `validate`). Gegen Supabase startet der User
  das Backend selbst (Entscheidung: "Ja, mit Vorabtest").

## Nicht im Scope
- Automatisches Stornieren unbezahlter Buchungen nach einer Frist
- Asynchrone Zahlungsarten (SEPA usw.) und Refunds allgemein
- Änderungen an der Zahlungsseite aus Task 008

## Nicht anfassen
- Webhook-Signaturprüfung (`Webhook.constructEvent`), `SecurityConfig`
- Rechnungserzeugung (`InvoiceServiceImpl`), Preis- und Rabattberechnung
- Admin-Override `PUT /payment/{id}/confirm`
- Bestehende Flyway-Migrationen (nur neue `V8`). Keine neuen Dependencies, keine Secrets lesen
