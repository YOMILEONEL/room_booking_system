# Kundengebundene Rabattcodes mit Einlöse-Status

## Problem
Alle Rabattcodes sind heute allgemein: Jeder Kunde (außer Organisationen) kann jeden aktiven Code im
Gültigkeitszeitraum beliebig oft einlösen. Es gibt keine Codes für einen bestimmten Kunden und keinen
Einlöse-Status. Im Admin-Bereich (`/admin/discount-codes`) sieht man nur "Aktiv"/"Inaktiv" und den Zeitraum.
Ob ein Code abgelaufen ist oder schon eingelöst wurde, ist nicht erkennbar.

## Ziel
Der Admin kann beim Anlegen eines Rabattcodes optional einen **Kunden** festlegen. Ein kundengebundener Code:
- kann nur von diesem Kunden eingelöst werden,
- wird bei der Einlösung als **eingelöst (konsumiert)** markiert und ist danach nicht mehr verwendbar.

Allgemeine Codes (ohne Kunde) verhalten sich unverändert. Der Admin sieht in der Rabattcode-Übersicht für
**alle** Codes, auch abgelaufene, den Status sowie bei kundengebundenen Codes den Kunden und die Einlösung.

## Ausgangslage (geprüft)
- `discount/model/DiscountCode.java`: `id` (UUID), `code` (unique), `type` (`PERCENT`/`ABSOLUTE`), `value`,
  `validFrom`, `validUntil`, `active`. Tabelle `discount_codes` (in `V1__baseline_schema.sql`).
  - Stand 2026-12-04 (Task 009): Die DB ist **PostgreSQL (Supabase)**, alle IDs `uuid`. Flyway ist aktiv, die alten
    MySQL-Migrationen sind durch `V1__baseline_schema.sql` (PostgreSQL) ersetzt. Siehe
    `bookingssystem/src/main/resources/db/migration/README.md`.
- `DiscountCodeController` (`/discount-code`): `POST` anlegen, `GET` alle, `DELETE /{id}`, alles nur Admin.
  `DiscountCodeResponseDTO` spiegelt die Felder.
- `DiscountCodeServiceImpl.applyDiscount(code, amount)`: prüft `active` und den Zeitraum, berechnet den Betrag. Den
  Kunden kennt die Methode nicht.
- `BookingServiceImpl.createBookingFor(user, …, discountCode)` (in einer Transaktion mit `addBooking` und
  `addBookingForCustomer`):
  - Organisationen dürfen keine Codes einlösen (400).
  - Ruft `applyDiscount` auf und speichert den Codetext in `payment.appliedDiscountCode`. Die Zahlung ist dann `PENDING`.
- `BookingServiceImpl.deleteBooking`: Unbezahlte und nicht laufende Buchungen dürfen gelöscht werden.
- `PaymentStatus`: nur `PENDING`, `PAID`.
- Frontend: `components/DiscountCodeAdmin.tsx` (Formular und Liste, Badge Aktiv/Inaktiv, Zeitraum) unter
  `admin/discount-codes/page.tsx`. Client: `api/discountCode.api.ts`. Kunden geben den Code in `BookingAdd.tsx`
  ein ("Rabattcode (optional)").
- Letzte Migration: `V2__add_duplicate_payments.sql` (Task 009).

## Backend
- Migration `V3__add_customer_bound_discount_codes.sql` (**PostgreSQL**-Syntax), alles nullable:
  - `customer_id uuid` (FK auf `users(id)`)
  - `consumed_at timestamp(6) with time zone`
  - `consumed_by_booking_id uuid` (FK auf `booking(booking_id)`, `ON DELETE SET NULL`)
  - Mit dem Postgres-Migrationstest prüfen (`FlywayPostgres*Test`, siehe Migrations-README).
- `DiscountCode`: `customer` (ManyToOne, optional), `consumedAt`, `consumedByBooking`.
- **Anlegen** (`POST /discount-code`): optional `customerEmail` im Request.
  - Unbekannte E-Mail ergibt 400 mit klarer Meldung.
  - Der Kunde muss ein Kunde sein (kein Admin, keine Organisation, weil Organisationen keine Codes einlösen
    dürfen), sonst 400.
- **Einlösen** (`applyDiscount` bzw. neue Methode mit Nutzer und Buchung, aufgerufen aus `createBookingFor`):
  - Allgemeiner Code: unverändert.
  - Kundengebundener Code: Er ist nur gültig, wenn `customer` der **gebuchte** Kunde ist. Bei
    `addBookingForCustomer` ist das der Kunde, nicht der Admin. Außerdem darf er noch nicht eingelöst sein,
    und `active` und der Zeitraum müssen passen.
  - Ein fremder oder bereits eingelöster Code ergibt 400 mit derselben neutralen Meldung wie ein unbekannter
    Code. Es wird nicht verraten, dass der Code existiert oder wem er gehört.
  - Die Einlösung **atomar** setzen: bedingtes Update (`… WHERE id = ? AND consumed_at IS NULL`, Anzahl
    geänderter Zeilen prüfen) oder Pessimistic Lock. Zwei gleichzeitige Buchungen dürfen den Code nicht
    beide nutzen.
  - Läuft in derselben Transaktion wie die Buchung. Scheitert die Buchung, wird die Einlösung zurückgerollt.
- **Freigeben:** Wird eine Buchung mit kundengebundenem Code gelöscht (`deleteBooking`, nur unbezahlte Buchungen
  möglich), werden `consumedAt` und `consumedByBooking` wieder zurückgesetzt. Der Kunde kann den Code dann erneut
  nutzen (siehe Entscheidung 1).
- **Löschen eines Codes** (`DELETE /discount-code/{id}`): Ein bereits eingelöster Code darf nicht gelöscht werden
  (409), damit die Historie erhalten bleibt. Alternative ist Deaktivieren.
- **Antwort** (`DiscountCodeResponseDTO`), zusätzliche Felder:
  - `customerId` (string | null)
  - `customerEmail` (string | null)
  - `customerName` (string | null, `displayName`)
  - `consumedAt` (ISO-Zeitstempel | null)
  - `consumedByBookingId` (string | null)
  - `status`, serverseitig berechnet: `INACTIVE` (`active = false`), `CONSUMED`, `EXPIRED` (`validUntil` < heute),
    `SCHEDULED` (`validFrom` > heute) oder `ACTIVE`. Die Reihenfolge der Prüfung ist genau diese.
- `GET /discount-code` liefert weiterhin **alle** Codes, auch abgelaufene und eingelöste, sortiert nach `validUntil`
  absteigend.
- **Neu: `GET /discount-code/mine`**, für jeden eingeloggten Nutzer:
  - liefert nur die **eigenen kundengebundenen** Codes mit Status `ACTIVE` oder `SCHEDULED`
  - sortiert nach `validUntil` aufsteigend (bald ablaufende zuerst)
  - allgemeine Codes werden **nicht** gezeigt, damit Werbecodes nicht für alle sichtbar werden
  - eingelöste, abgelaufene und inaktive Codes werden nicht gezeigt
  - eigenes DTO (z. B. `MyDiscountCodeDTO`) mit nur `code`, `type`, `value`, `validFrom`, `validUntil`, `status`;
    keine IDs anderer Entitäten, keine Buchungs- oder Kundendaten
  - Admins und Organisationen erhalten eine leere Liste
  - Diese Route muss vor `/{id}`-Routen greifen und darf nicht mit `DELETE /{id}` kollidieren
  - `@Operation`/`@ApiResponses` (200, 401)
- `@Operation`/`@ApiResponses` für die geänderten Endpunkte aktualisieren.
- Tests:
  - Service: allgemeiner Code bleibt mehrfach nutzbar; kundengebundener Code ist für den richtigen Kunden einmal
    nutzbar und danach 400; fremder Kunde 400; abgelaufen 400; Freigabe beim Löschen der Buchung; Statusberechnung
    für alle 5 Fälle; Anlegen mit unbekannter E-Mail, Admin oder Organisation 400; eingelösten Code löschen 409.
  - Integration: Admin bucht für Kunden mit dessen Code (wird konsumiert). Ein zweiter Versuch ergibt 400.
  - Nebenläufigkeit: Zwei parallele Einlösungen desselben Codes ergeben genau einen Erfolg (Integrationstest mit
    zwei Threads oder ein Test des bedingten Updates auf Repository-Ebene).
  - Ein Kunde mit zwei eigenen Codes kann beide nacheinander in zwei verschiedenen Buchungen einlösen.
  - `GET /discount-code/mine`:
    - liefert nur eigene `ACTIVE` und `SCHEDULED` Codes
    - keine fremden, allgemeinen, eingelösten oder abgelaufenen Codes
    - ohne Login 401
    - Admin erhält eine leere Liste
    - nach dem Löschen einer Buchung erscheint der freigegebene Code wieder

## Frontend
- `api/discountCode.api.ts`: neue Felder im Typ `DiscountCode` (siehe oben) und `customerEmail?` im
  Create-Request. Typ `DiscountCodeStatus`.
- `components/DiscountCodeAdmin.tsx`:
  - Formular: optionales Feld "Kunde (E-Mail)". Leer bedeutet allgemeiner Code. Fehler vom Server (unbekannt,
    kein Kunde) anzeigen.
  - Liste: Badge je `status`: Aktiv (success), Geplant (info/neutral), Abgelaufen (neutral), Inaktiv (neutral),
    Eingelöst (z. B. warning).
    - Bei kundengebundenen Codes Name und E-Mail des Kunden.
    - Bei eingelösten Codes Datum der Einlösung und Buchungs-ID (gekürzt).
  - Filter über der Liste: Alle / Aktiv / Geplant / Abgelaufen / Eingelöst / Inaktiv, zusätzlich "nur
    kundengebundene". Standard ist "Alle", damit abgelaufene Codes sichtbar sind.
  - "Löschen" ist bei eingelösten Codes ausgeblendet oder deaktiviert (Server liefert sonst 409).
- `BookingAdd.tsx`: keine Logikänderung. Die neutrale Fehlermeldung vom Server wird wie bisher angezeigt.

### Kundenansicht im Profil
- `api/discountCode.api.ts`: `fetchMyDiscountCodes(): Promise<MyDiscountCode[]>` gegen `GET /discount-code/mine`.
- `profile/page.tsx`: neuer Abschnitt "Meine Rabattcodes", nur für Nutzer, die keine Admins und keine
  Organisationen sind.
  - Liste mit Code (gut lesbar, Monospace), Wert ("15 %" bzw. "10,00 €" im bestehenden Währungsformat) und
    Gültigkeit (`TT.MM.JJJJ – TT.MM.JJJJ`, `lib/formatDate.ts`).
  - Status-Badge "Gültig" bzw. "Gültig ab TT.MM.JJJJ".
  - Button "Kopieren" pro Code (Clipboard-API, Rückmeldung "Kopiert").
  - Hinweis: "Pro Buchung kann ein Rabattcode eingelöst werden."
  - Lade-, Fehler- und Leerzustand ("Du hast aktuell keine persönlichen Rabattcodes.").
  - Nach dem Löschen einer Buchung im Profil (falls dort möglich) die Liste neu laden, damit ein freigegebener
    Code wieder erscheint.
- `profile/page.tsx` enthält einen bekannten Altlast-Error (`react-hooks/set-state-in-effect`). Es darf kein
  weiterer dazukommen. Das Laden also ohne synchrones `setState` im Effect-Body (Muster wie in `rooms/[id]/page.tsx`).
- Keine neuen Lint-Errors. `DiscountCodeAdmin.tsx` hat einen bekannten Altlast-Error
  (`react-hooks/set-state-in-effect`), es darf kein weiterer dazukommen.

## Akzeptanzkriterien
- [ ] Admin kann einen Code für einen bestimmten Kunden (per E-Mail) anlegen. Ungültige Kunden werden mit 400
      abgelehnt.
- [ ] Nur dieser Kunde kann den Code einlösen. Andere erhalten dieselbe Meldung wie bei einem unbekannten Code.
- [ ] Nach der Einlösung ist der Code als eingelöst markiert (Zeitpunkt und Buchung) und kann nicht erneut
      eingelöst werden, auch nicht bei gleichzeitigen Buchungen.
- [ ] Allgemeine Codes funktionieren unverändert (mehrfach nutzbar).
- [ ] Löschen einer unbezahlten Buchung gibt den kundengebundenen Code wieder frei.
- [ ] Die Admin-Übersicht zeigt **alle** Codes inkl. abgelaufener und eingelöster mit Status, Kunde und Einlösung,
      filterbar.
- [ ] Eingelöste Codes können nicht gelöscht werden (409).
- [ ] Ein Kunde kann mehrere eigene Codes haben. Pro Buchung wird genau einer eingelöst.
- [ ] Der Kunde sieht im Profil alle seine verfügbaren (gültigen und geplanten) persönlichen Codes, aber keine
      fremden, allgemeinen, eingelösten oder abgelaufenen.
- [ ] Backend-Tests, Typecheck und Build grün; keine neuen Lint-Errors.

## Entscheidungen (vom User getroffen, 2026-10-01)
1. **Zeitpunkt "konsumiert": bei der Buchung.** Der Code wird direkt mit der Buchung verbunden, auch wenn sie
   noch nicht bezahlt ist (Zahlung `PENDING`). Danach kann keine andere Buchung den Code nutzen. Nur wenn diese
   Buchung entfernt wird, wird der Code wieder frei und ist erneut einlösbar. Die Stripe- und Zahlungslogik
   bleibt unverändert.
2. **Admin-Ansicht: bestehende Rabattcode-Seite** `/admin/discount-codes`. Keine Kachel auf dem Dashboard,
   `AdminDashboardDto` bleibt unverändert.
3. **Ein Code gehört genau einem Kunden. Ein Kunde kann mehrere Codes haben.** Pro Buchung kann **genau ein**
   Code eingelöst werden. Das bleibt wie heute: ein Feld `discountCode` im Buchungs-Request, kein Kombinieren
   mehrerer Codes.
4. **Der Kunde sieht im Profil alle seine verfügbaren Rabattcodes** (siehe Abschnitt "Kundenansicht im Profil").

## Nicht anfassen
- Preisberechnung (`CustomerType.applyPricing`, Rabattberechnung selbst) und die Regel "Organisationen keine Codes"
- Stripe-/Zahlungslogik (`payment/`, Webhook)
- Admin-Dashboard (`AdminDashboardDto`, `admin/page.tsx`)
- Login/JWT, `SecurityConfig`
- Bestehende Flyway-Migrationen (nur neue `V3`)
- Keine neuen Dependencies, keine Secrets lesen
