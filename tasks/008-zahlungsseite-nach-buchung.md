# Zahlungsseite direkt nach der Buchung

## Problem
Nach "Buchen" bleibt der Kunde auf der Raumseite und sieht nur "Buchung wurde erfolgreich angelegt. Preis: …".
Um zu bezahlen, muss er selbst ins Profil wechseln, die Buchung in "Meine Buchungen" suchen und dort auf
"Jetzt bezahlen" klicken. Viele Buchungen bleiben deshalb unbemerkt auf `PENDING`.

## Ziel
Nach einer erfolgreichen Buchung landet der Kunde **automatisch auf einer Zahlungsseite** für genau diese
Buchung. Dort sieht er die Zusammenfassung (Raum, Zeitraum, Betrag, ggf. Rabattcode) und kann mit einem Klick
über Stripe bezahlen. Nach Stripe kommt er auf diese Seite zurück und sieht das Ergebnis.

Zahlt er nicht (Seite verlassen, auf "Später bezahlen" geklickt, bei Stripe abgebrochen, Zahlung fehlgeschlagen),
bleibt die Buchung `PENDING` und kann wie heute im Profil über "Jetzt bezahlen" bezahlt werden.

## Ausgangslage (geprüft)
- `components/BookingAdd.tsx` (eingebunden in `rooms/[id]/page.tsx`): `handleAddBooking` ruft für Kunden
  `createBooking(...)` auf, zeigt eine Erfolgsmeldung, setzt das Formular zurück und ruft `onBooked()` auf. Es gibt
  keine Weiterleitung. Die Antwort ist eine `Booking` mit `bookingId` und `payment` (`id`, `amount`, `status`,
  `appliedDiscountCode`).
  - Admin-Zweig: `createBookingForCustomer(...)`. Der Admin bucht für einen Kunden und bezahlt nicht selbst.
- `components/BookingTable.tsx`: `handlePayNow(paymentId)` → `createCheckoutSession(paymentId)` →
  `window.location.href = url`. Der Button erscheint nur für Kunden/Organisationen bei `payment.status === "PENDING"`.
- `api/payment.api.ts`: `createCheckoutSession(paymentId)` → `POST /payment/{id}/checkout-session`.
- `api/booking.api.ts`: `fetchBookings`, `createBooking`, `createBookingForCustomer`, `deleteBooking`. Es gibt
  **keine** Funktion für eine einzelne Buchung.
- Backend `GET /booking/get/{id}` existiert schon (`BookingController.getBooking`): 200, 401, 403 (fremde Buchung,
  kein Admin), 404, inkl. `@Operation`/`@ApiResponses`. Es ist **kein neuer Endpunkt nötig**.
- `payment/service/StripeServiceImpl.createCheckoutSessionUrl(paymentId)`:
  - `success_url` ist fest `frontendUrl + "/profile?payment=success"`.
  - `cancel_url` ist fest `frontendUrl + "/profile?payment=cancelled"`.
  - Die Buchung ist über `payment.getBooking()` bekannt.
- `profile/page.tsx`: `PaymentStatusBanner` liest `?payment=success|cancelled` und zeigt einen Hinweis.
- Der Status `PAID` wird nur durch den Webhook gesetzt (`checkout.session.completed`), asynchron zum Redirect
  (siehe `docs/stripe-payments.md`). Nach der Rückkehr von Stripe kann die Buchung noch kurz `PENDING` sein.
- Bei abgelehnter Karte bleibt der Kunde auf der Stripe-Seite und kann es dort erneut versuchen. Zurück kommt er
  nur über den Zurück-Link (`cancel_url`) oder gar nicht (Tab geschlossen). Die Buchung bleibt dann `PENDING`.
- `components/AssistantChat.tsx` `confirmBooking` legt ebenfalls Buchungen über `createBooking` an.
- Unter `react_frontend/src/app/` gibt es noch keinen Ordner `bookings/`.

## Backend
- `StripeServiceImpl.createCheckoutSessionUrl`: `success_url` und `cancel_url` zeigen auf die neue Zahlungsseite
  der Buchung:
  - `frontendUrl + "/bookings/" + bookingId + "/payment?payment=success"`
  - `frontendUrl + "/bookings/" + bookingId + "/payment?payment=cancelled"`
  - Gilt für **alle** Checkouts, auch für die aus dem Profil gestarteten (siehe Entscheidung 1).
- Den Aufbau der URLs in eine kleine, testbare Methode auslagern (z. B. package-private
  `buildReturnUrl(UUID bookingId, String outcome)`), weil `StripeClient` im Service direkt erzeugt wird und
  schwer zu mocken ist.
- `@Operation`-Beschreibung von `POST /payment/{id}/checkout-session` anpassen: Rückkehr auf
  `/bookings/{bookingId}/payment`.
- Webhook, `markPaid`, Sicherheitsmodell und Endpunkte bleiben unverändert.
- Tests: Unit-Test für die URL-Methode (enthält die `bookingId`, beide Varianten `success`/`cancelled`, kein
  doppelter Slash bei `frontendUrl` mit und ohne abschließendem `/`).
- `docs/stripe-payments.md`: Ablaufdiagramm und Absatz zu `success_url` auf die neue Seite umstellen.

## Frontend
- `api/booking.api.ts`: `fetchBooking(bookingId): Promise<Booking>` gegen `GET /booking/get/{id}`.
- **Neue Seite `bookings/[id]/payment/page.tsx`** ("Zahlung"):
  - Nur eingeloggt (sonst wie andere Seiten nach `/login`). Lädt die Buchung über `fetchBooking`.
  - Zusammenfassung: Raumname, Zeitraum (`lib/formatDate.ts`), Betrag im bestehenden Währungsformat, ggf.
    eingelöster Rabattcode.
  - Zustände:
    - **Laden** und **Fehler** (403/404: "Buchung nicht gefunden." mit Link zum Profil).
    - **`PENDING`:** Button "Jetzt bezahlen" (startet `createCheckoutSession(payment.id)`, danach Redirect zu Stripe,
      Button während des Starts deaktiviert). Zweiter, schwächerer Button bzw. Link "Später bezahlen" → `/profile`.
      Kurzer Hinweis: "Du kannst die Zahlung jederzeit unter Profil → Meine Buchungen nachholen."
    - **`?payment=cancelled`** und Status `PENDING`: Hinweis "Zahlung abgebrochen oder nicht abgeschlossen", darunter
      wieder "Jetzt bezahlen" und "Später bezahlen".
    - **`?payment=success`** und Status noch `PENDING`: "Zahlung wird bestätigt …". Die Buchung alle 2 s neu laden,
      höchstens ca. 30 s lang. Wird sie `PAID`, Erfolgsansicht zeigen. Nach Ablauf: "Die Bestätigung dauert länger als
      erwartet. Prüfe den Status in deinem Profil." mit Link. Polling beim Verlassen der Seite stoppen.
    - **`PAID`:** Erfolgsansicht ("Buchung bezahlt") mit Link "Zu meinen Buchungen" (`/profile`). Kein Bezahl-Button.
    - Stripe nicht konfiguriert bzw. Fehler beim Start: Fehlermeldung vom Server anzeigen (`extractErrorMessage`),
      Hinweis, dass die Buchung gespeichert ist und später im Profil bezahlt werden kann.
  - `useSearchParams` in eine eigene Komponente mit `Suspense` legen (wie `PaymentStatusBanner` in
    `profile/page.tsx`), sonst schlägt der Build fehl.
  - Laden ohne synchrones `setState` im Effect-Body (Muster wie in `rooms/[id]/page.tsx`), damit kein neuer
    `react-hooks/set-state-in-effect`-Error entsteht.
  - Bestehende UI-Komponenten verwenden (`Card`, `Button`, `Alert`), keine neuen Dependencies.
- `components/BookingAdd.tsx`, Kunden-Zweig: nach erfolgreichem `createBooking` per
  `router.push(`/bookings/${result.bookingId}/payment`)` weiterleiten statt Erfolgsmeldung. Der Admin-Zweig bleibt
  unverändert (keine Weiterleitung).
- `components/BookingTable.tsx`: "Jetzt bezahlen" im Profil bleibt wie heute (direkt zu Stripe). Durch die geänderte
  `success_url`/`cancel_url` kommt der Kunde danach auf der Zahlungsseite der Buchung an.
- `profile/page.tsx`: `PaymentStatusBanner` entfernen, weil Stripe nicht mehr auf `/profile?payment=…` zurückleitet.
  `profile/page.tsx` hat einen bekannten Altlast-Lint-Error, es darf kein weiterer dazukommen.
- KI-Assistent (`AssistantChat.tsx`, `confirmBooking`): nach erfolgreicher Buchung in der Bestätigungsnachricht
  einen Link "Jetzt bezahlen" auf `/bookings/{bookingId}/payment` anzeigen, keine automatische Weiterleitung
  (Entscheidung 2). Der gespeicherte Verlauf (`logAssistantMessage`) bleibt reiner Text.

## Akzeptanzkriterien
- [ ] Kunde bucht einen Raum und landet sofort auf `/bookings/{id}/payment` mit Raum, Zeitraum und Betrag.
- [ ] "Jetzt bezahlen" führt zu Stripe. Nach erfolgreicher Testzahlung (`4242 4242 4242 4242`) kommt er auf die
      Zahlungsseite zurück, sieht "wird bestätigt" und, sobald der Webhook da ist, "Buchung bezahlt".
- [ ] Abbruch bei Stripe führt zurück auf die Zahlungsseite mit Hinweis und erneutem "Jetzt bezahlen".
- [ ] "Später bezahlen" führt ins Profil. Die Buchung ist dort `PENDING` und über "Jetzt bezahlen" bezahlbar.
- [ ] Eine bereits bezahlte Buchung zeigt auf der Zahlungsseite keinen Bezahl-Button.
- [ ] Fremde Buchungs-ID in der URL zeigt "Buchung nicht gefunden", keine Daten.
- [ ] Admin-Buchung für einen Kunden leitet **nicht** auf die Zahlungsseite weiter.
- [ ] Organisationen werden nach dem Buchen ebenfalls auf die Zahlungsseite geleitet.
- [ ] Bezahlen aus dem Profil führt nach Stripe ebenfalls zurück auf die Zahlungsseite der Buchung.
- [ ] Nach "Bestätigen" im KI-Assistenten erscheint ein Link "Jetzt bezahlen" zur Zahlungsseite, der Chat bleibt offen.
- [ ] Backend-Tests, Typecheck und Build grün; keine neuen Lint-Errors.
- [ ] Manuell mit laufendem `stripe listen` geprüft: Erfolg, Abbruch, abgelehnte Karte (`4000 0000 0000 9995`,
      danach Abbruch), "Später bezahlen" und Bezahlen aus dem Profil.

## Entscheidungen (vom User getroffen, 2026-12-03)
1. **Rückkehr von Stripe immer auf die Zahlungsseite**, auch wenn der Checkout im Profil gestartet wurde. Es gibt
   einen einzigen Ort für "wird bestätigt / bezahlt / abgebrochen". `PaymentStatusBanner` im Profil fällt weg.
2. **KI-Assistent: keine automatische Weiterleitung.** Nach "Bestätigen" im Chat zeigt die Bestätigungsnachricht
   ("Gebucht: …") zusätzlich einen Link "Jetzt bezahlen" auf `/bookings/{bookingId}/payment`. Der Chat bleibt offen.
   Die `bookingId` kommt aus der Antwort von `createBooking`.
3. **Organisationen:** gleicher Ablauf wie Kunden (Weiterleitung auf die Zahlungsseite nach dem Buchen).

## Nicht im Scope
- Mehrere offene Checkout-Sessions für dieselbe Zahlung (z. B. Zahlungsseite und Profil in zwei Tabs) und das
  daraus entstehende Risiko einer Doppelzahlung: eigener Task `009-doppelzahlung-checkout-sessions.md`.
- Automatisches Stornieren unbezahlter Buchungen nach einer Frist.
- Asynchrone Zahlungsarten (SEPA usw.) und Refunds.

## Nicht anfassen
- Webhook (`StripeWebhookController`, `handleWebhookEvent`), `PaymentServiceImpl.markPaid`, Rechnungserzeugung
- `SecurityConfig`, Login/JWT
- Preis- und Rabattberechnung, Kollisionsprüfung der Buchung
- Admin-Buchungsablauf (`createBookingForCustomer`)
- Keine neuen Flyway-Migrationen, keine neuen Dependencies, keine Secrets lesen
