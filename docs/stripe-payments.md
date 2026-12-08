# Stripe-Zahlungen (Test-Modus)

Zahlungen laufen über **Stripe Checkout** im Test-Modus - kostenlos, keine echten Kartendaten
nötig (Testkarte `4242 4242 4242 4242`). Eine Buchung wird ausschließlich durch eine erfolgreiche
Stripe-Zahlung von `PENDING` auf `PAID` gesetzt; es gibt keinen "Admin bestätigt manuell"-Weg mehr
in der Oberfläche (siehe "Admin-Override" unten für den technischen Rest davon).

## Ablauf

```
Buchung anlegen (BookingServiceImpl.createBookingFor)
  → Payment mit Status PENDING

Person klickt "Jetzt bezahlen" (BookingTable.tsx, nur Kunde/Organisation, nicht Admin)
  → POST /payment/{id}/checkout-session
  → Backend legt eine Stripe Checkout Session an (client_reference_id = Payment-ID)
  → Antwort: { url }  →  Frontend leitet den Browser dorthin weiter

Stripe-gehostete Zahlungsseite
  → Person zahlt mit einer Testkarte

  ├─ Redirect zurück zu /bookings/{bookingId}/payment?payment=success bzw. ?payment=cancelled
  │   (sofort; die Seite wartet bei success per Polling auf die Bestätigung durch den Webhook)
  └─ Asynchron, unabhängig vom Redirect: Stripe schickt einen Webhook
       POST /payment/stripe/webhook (checkout.session.completed)
       → Signatur geprüft, Payment über client_reference_id gefunden
       → Payment auf PAID gesetzt, Rechnung erzeugt (PaymentServiceImpl.markPaid,
         wiederverwendet von InvoiceServiceImpl.generateForPayment)
```

**Wichtig**: Der Redirect zurück (`success_url`) bedeutet nicht zwingend, dass die Buchung schon
als bezahlt in der DB steht - das passiert erst, wenn der Webhook ankommt (in der Praxis meist
innerhalb von Sekunden, aber nicht synchron mit dem Redirect). Die Zahlungsseite
`/bookings/{bookingId}/payment` zeigt deshalb bei `?payment=success` "Zahlung wird bestätigt …"
und lädt die Buchung per Polling neu, bis sie `PAID` ist. Das gilt für alle Checkouts, auch die
aus dem Profil gestarteten. Aufgebaut wird die URL in `StripeServiceImpl.buildReturnUrl`.

## Warum Stripe Checkout (gehostete Seite), nicht Stripe Elements

Checkout Sessions statt eines eingebetteten Kartenformulars (Stripe Elements/Payment Intents):
kein Stripe.js im Frontend nötig, keine Kartendaten laufen jemals durch eigenen Code - der
komplette PCI-Compliance-Scope bleibt bei Stripe. Nur ein Redirect zur von Stripe gehosteten Seite
und zurück, passt zum bereits redirect-basierten Stil dieser App (z. B. NextAuth-Login) und ist
der von Stripe selbst empfohlene einfachste Einstieg.

## Wiederverwendung der Session und Doppelzahlungen

- **Pro Zahlung höchstens eine offene Session.** Beim erneuten "Jetzt bezahlen" ruft das Backend die
  gespeicherte Session bei Stripe ab: `open` → dieselbe URL, `expired` oder Abruf fehlgeschlagen →
  neue Session, `complete` (bei Stripe bezahlt, Webhook noch nicht verarbeitet) → `409 "Zahlung wird
  gerade bestätigt"`. Die Zahlung wird dabei per `SELECT ... FOR UPDATE` gesperrt, parallele Klicks
  erzeugen also genau eine Session.
- **Gültigkeit 30 Minuten** (`StripeServiceImpl.SESSION_VALIDITY`, `expires_at`; Stripe verlangt
  mindestens 30 Minuten, daher 1 Minute Sicherheitsabstand). Danach legt der nächste Klick eine neue an.
- **Doppelzahlung erkannt**: Kommt `checkout.session.completed` für eine bereits `PAID`e Zahlung mit
  einer *anderen* Session, bleibt der Status unverändert, das Backend loggt WARN und speichert einen
  Eintrag in `duplicate_payments` (einmal pro Session). Stripe bekommt weiterhin 200.
- **Webhook serialisiert**: `PaymentService.applyStripePayment` lädt die Zahlung in einer Transaktion
  mit demselben Row-Lock, parallele Webhooks (und Checkout-Aufrufe) laufen also nacheinander.
  Als "gleiche Session, Redelivery" gilt nur `Payment.paidStripeSessionId` (vom Webhook gesetzt);
  wurde manuell bestätigt (`PUT /payment/{id}/confirm`), ist es leer, und eine spätere Stripe-Zahlung
  zählt als Doppelzahlung.
- **Admin-Seite `/admin/duplicate-payments`** (API: `GET /payment/duplicates`,
  `PUT /payment/duplicates/{id}/resolve`): Der Betrag wird manuell im Stripe-Dashboard erstattet,
  danach "als erledigt" markieren (`resolvedAt`). Es gibt keine automatische Erstattung.

## Beteiligte Dateien

| Datei | Rolle |
|---|---|
| `payment/model/Payment.java` | Feld `stripeCheckoutSessionId` (aktuelle Session, wird zur Wiederverwendung gelesen; nicht für die Zuordnung im Webhook) |
| `payment/service/StripeGateway.java`/`Impl` | Dünne Naht um die Stripe-API (Session anlegen/abrufen), damit der Service ohne Netzwerk testbar ist |
| `payment/model/DuplicatePayment.java` | Tabelle `duplicate_payments` (Migration `V2`): erkannte Doppelzahlungen |
| `payment/service/StripeService.java`/`Impl` | Checkout Session anlegen, Webhook verifizieren+verarbeiten |
| `payment/service/PaymentService.java`/`Impl` | `markPaid(Payment)` - die eigentliche "auf bezahlt setzen + Rechnung erzeugen"-Logik, von Stripe-Webhook **und** Admin-Override genutzt |
| `payment/Controller/PaymentController.java` | `POST /payment/{id}/checkout-session`, Admin: `GET /payment/duplicates`, `PUT /payment/duplicates/{id}/resolve` |
| `payment/Controller/StripeWebhookController.java` | `POST /payment/stripe/webhook` (öffentlich) |
| `user/configuration/SecurityConfig.java` | Erlaubt `/payment/stripe/webhook` ohne Bearer-Token |
| `react_frontend/src/app/api/payment.api.ts` | `createCheckoutSession(paymentId)` |
| `react_frontend/src/app/components/BookingTable.tsx` | "Jetzt bezahlen"-Button (nur Kunde/Organisation, `payment.status === "PENDING"`) |
| `react_frontend/src/app/bookings/[id]/payment/page.tsx` | Zahlungsseite: Zusammenfassung, Bezahlen, Erfolg/Abbruch-Hinweis und Polling nach dem Stripe-Redirect |

## Lokal testen: Webhook-Weiterleitung einrichten

**Das ist der wichtigste Schritt** - ohne ihn sieht die Integration verbunden aus (der Checkout
läuft durch), aber die Buchung bleibt für immer `PENDING`, weil Stripes Server `localhost:8080`
nicht direkt erreichen können.

1. Stripe CLI installieren - am einfachsten über npm (bereits vorhanden, kein neues
   Paketmanagement nötig):
   ```bash
   npm install -g @stripe/cli
   stripe --version   # zur Kontrolle
   ```
   Alternativen (Scoop, direkter ZIP-Download) stehen in der
   [offiziellen Anleitung](https://docs.stripe.com/stripe-cli).
2. `stripe login` (öffnet den Browser, einmalig; danach `Done!` in der Konsole).
3. Weiterleitung starten - **dieses Terminal muss während des gesamten Tests offen und aktiv
   bleiben**, sonst kommt das Event nie an:
   ```bash
   stripe listen --events checkout.session.completed --forward-to localhost:8080/payment/stripe/webhook
   ```
   Neuere CLI-Versionen (getestet: 1.52.1) verlangen `--events` (oder `--all-snapshot`)
   explizit - ohne die Angabe bricht der Befehl sofort mit "must specify events to forward"
   ab. Gibt danach eine Zeile wie `Ready! Your webhook signing secret is whsec_...` aus - dieser
   Wert kommt als `STRIPE_WEBHOOK_SECRET` in `bookingssystem/.env`. **Bleibt über Neustarts von
   `stripe listen` hinweg gleich** (offiziell von Stripe dokumentiert) - nur einmal eintragen,
   nicht bei jedem `stripe listen`-Start neu.
4. `STRIPE_SECRET_KEY` (Test-Key, beginnt mit `sk_test_`) von
   [dashboard.stripe.com/test/apikeys](https://dashboard.stripe.com/test/apikeys) ebenfalls in
   `bookingssystem/.env` eintragen, Backend-Container neu bauen (`docker compose up -d --build
   backend`).
5. **Reihenfolge beachten**: `stripe listen` muss schon laufen, **bevor** "Jetzt bezahlen"
   geklickt wird - eine bereits abgeschlossene Zahlung sendet ihr Event nicht nachträglich, wenn
   `stripe listen` erst danach gestartet wird (live selbst so erlebt: die erste Testzahlung blieb
   PENDING, weil die Weiterleitung zu dem Zeitpunkt noch nicht lief; ein zweiter Versuch mit
   bereits laufendem `stripe listen` hat funktioniert). Im Zweifel: `stripe listen` starten, "Ready!"
   abwarten, erst dann bezahlen.
6. Buchung anlegen, "Jetzt bezahlen" klicken, mit einer Testkarte bezahlen (siehe Tabelle unten) -
   in der `stripe listen`-Konsole erscheint das eingehende Event mit dem HTTP-Status der
   Weiterleitung (`[200]` = angekommen und akzeptiert), im Backend-Log (`docker logs
   booking-backend`) eine Zeile `payment ... marked PAID via webhook`. **Keine Zeile im
   Backend-Log ist dagegen kein Fehlersignal für sich genommen** - vor dieser Zeile loggt der
   Handler nur, wenn etwas auffällig war (unbekannte Zahlung, fehlende Signatur, ...); am
   zuverlässigsten ist, einfach `/profile` neu zu laden und den Status dort zu prüfen.

Für einen deployten Server (öffentlich erreichbare URL) stattdessen ein Webhook-Endpoint im
[Stripe-Dashboard](https://dashboard.stripe.com/webhooks) anlegen (Event `checkout.session.completed`
abonnieren) und dessen Signing Secret als `STRIPE_WEBHOOK_SECRET` verwenden - kein `stripe listen`
nötig, da der Webhook dann direkt zustellbar ist.

## Testkarten

| Szenario | Kartennummer |
|---|---|
| Zahlung erfolgreich | `4242 4242 4242 4242` |
| Erfordert 3-D-Secure-Authentifizierung | `4000 0025 0000 3155` |
| Zahlung abgelehnt | `4000 0000 0000 9995` |

Beliebiges zukünftiges Ablaufdatum, beliebiger 3-stelliger CVC, beliebige Postleitzahl - im
Test-Modus wird nichts davon echt geprüft.

## Sicherheitsmodell

`/payment/stripe/webhook` ist in `SecurityConfig` bewusst `permitAll()` - Stripe schickt keinen
Bearer-Token. Die Sicherheit kommt stattdessen aus `Webhook.constructEvent(payload, sigHeader,
webhookSecret)` (Stripe Java SDK): jede Anfrage ohne gültige `Stripe-Signature` (signiert mit dem
Webhook-Secret, das nur Stripe und dieses Backend kennen) wird mit 400 abgelehnt, **bevor**
irgendetwas mit dem Inhalt passiert. Ohne diese Prüfung könnte jeder mit einem einfachen POST an
den Endpunkt beliebige Buchungen als bezahlt markieren.

`POST /payment/{id}/checkout-session` bleibt dagegen normal authentifiziert
(`requireOwnerOrAdmin`) - nur die eigene Buchung (oder als Admin jede) kann bezahlt werden.

## Admin-Override: `PUT /payment/{id}/confirm`

Bleibt im Backend bestehen (nutzt intern dieselbe `markPaid`-Logik wie der Stripe-Webhook),
ist aber **bewusst nicht mehr in der Admin-Oberfläche verdrahtet** - im Normalbetrieb soll wirklich
nur Stripe eine Zahlung bestätigen. Gedacht als technischer Fallback für Fälle, die Stripe nicht
abdeckt (z. B. eine vor Ort bar bezahlte Buchung), erreichbar nur direkt über die API/Swagger UI
von einem Admin-Konto aus.

## Konfiguration

```
# bookingssystem/.env
STRIPE_SECRET_KEY=sk_test_…      # https://dashboard.stripe.com/test/apikeys
STRIPE_WEBHOOK_SECRET=whsec_…    # von "stripe listen" oder einem Dashboard-Webhook

# .env (Projekt-Root, docker-compose.yml)
APP_FRONTEND_URL=http://localhost:3000   # optional, Default passt für lokale Entwicklung
```

Beide Stripe-Werte leer lassen deaktiviert den Bezahlvorgang kontrolliert: `createCheckoutSession`
wirft eine klare Fehlermeldung ("Stripe ist auf diesem Server nicht konfiguriert") statt eines
Absturzes, der Rest der App läuft normal weiter - gleiches Muster wie `OPENAI_API_KEY`.

## Bekannte Grenzen

- **Nur `checkout.session.completed` behandelt.** Kartenzahlungen schließen synchron ab, das
  deckt den Regelfall vollständig ab. Asynchrone Zahlungsmethoden (z. B. SEPA-Lastschrift, die
  Tage braucht) bräuchten zusätzlich `checkout.session.async_payment_succeeded`/
  `..._payment_failed` - nicht implementiert, da Checkout hier nur Kartenzahlung anbietet.
- **Keine automatischen Rückerstattungen/Refunds.** Doppelzahlungen werden nur erkannt und angezeigt, erstattet wird manuell im Stripe-Dashboard. Weder eine Oberfläche dafür noch ein Webhook-Handler für
  `charge.refunded` - eine Rückerstattung im Stripe-Dashboard ändert den `PAID`-Status hier nicht
  automatisch zurück.
- **Lock während Stripe-Aufrufen.** `createCheckoutSessionUrl` hält Zeilen-Lock und DB-Verbindung während `retrieve`/`create` bei Stripe; ein hängendes Stripe blockiert damit auch den Webhook derselben Zahlung. Begrenzt durch Timeouts im `StripeGatewayImpl` (5 s Connect, 15 s Read, Client einmal erzeugt).
- **Restfenster bei Doppelzahlung.** Eine bereits geöffnete Stripe-Seite (anderer Tab) kann bis zum Ablauf der Session (30 Minuten) noch bezahlt werden; das wird nur erkannt, nicht verhindert.
- **Kein Stripe-Connect/Marketplace-Modell.** Ein einzelnes Stripe-Konto für den gesamten
  Betreiber, keine Auszahlung an einzelne Raumanbieter.
- **Kein Retry/Backoff bei einem vorübergehend nicht erreichbaren Backend.** Stripe wiederholt
  fehlgeschlagene Webhook-Zustellungen zwar automatisch (mehrere Stunden lang, exponentiell), aber
  das Backend selbst tut nichts Aktives, um eine verpasste Zustellung nachzuholen - siehe Stripes
  eigenes [Dashboard → Webhooks](https://dashboard.stripe.com/webhooks) für den Zustellstatus im
  Zweifelsfall.
