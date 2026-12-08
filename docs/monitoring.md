# Monitoring (Prometheus + Loki + Grafana)

Lokaler Observability-Stack für das Backend: **Metriken** (Request-Latenzen, Fehlerraten, JVM,
...) über Prometheus, **Logs** (inkl. Fehlertexte/Stacktraces) über Loki, beides zusammengeführt
in Grafana. Kein separater Log-Shipper-Container (z. B. Promtail) nötig - das Backend pusht seine
Logs direkt aus Logback an Loki.

## Warum Metriken UND Logs

Prometheus beantwortet "wie viele Fehler, wie oft, welcher Trend" (Zahlen). Es sagt aber nicht,
**was** der Fehler war - dafür braucht es die eigentlichen Log-Zeilen inkl. Stacktrace, die nur
Loki durchsuchbar macht. Beide zusammen in Grafana: ein Anstieg in einem Prometheus-Panel
("http_server_requests_seconds_count{status=~"5.."}") lässt sich direkt zu den passenden
Loki-Log-Zeilen im selben Zeitfenster verfolgen.

## Starten

Läuft **nicht** bei einem normalen `docker compose up -d` mit - nur explizit über das
`monitoring`-Profil, damit das Standard-Setup (nur `backend`+`frontend`) unverändert bleibt:

```bash
docker compose --profile monitoring up -d
```

| Was | URL |
|---|---|
| Grafana | http://localhost:3001 (Login: `admin` / `admin` bzw. `GRAFANA_ADMIN_PASSWORD` aus `.env`) |
| Prometheus | http://localhost:9090 |
| Loki (rohe HTTP-API) | http://localhost:3100 |

Grafana hat Prometheus und Loki bereits als Datenquellen vorkonfiguriert
(`monitoring/grafana/provisioning/datasources/datasources.yml`) - kein manuelles "Add data
source" nötig. Unter **Explore** direkt Metriken (Prometheus) oder Logs (Loki, z. B. Query
`{app="bookingssystem"}`) durchsuchen.

`docker compose up -d` (ohne `--profile monitoring`) stoppt oder startet die drei
Monitoring-Container nicht mit - sie laufen unabhängig weiter bzw. bleiben aus, je nachdem, was
zuletzt explizit gestartet wurde. Zum gezielten Stoppen: `docker compose --profile monitoring
stop prometheus loki grafana`.

Läuft das Backend schon, bevor Loki gestartet wird, gehen die Log-Zeilen aus diesem Zeitraum (z. B.
die Start-Meldungen) nicht nach Loki - im Backend-Log erscheinen dann `ERROR ... loki4j ...
UnresolvedAddressException`-Zeilen. Harmlos; wer die Start-Logs in Loki sehen will, startet danach
einmal `docker compose restart backend`.

## Dashboards

Die Dashboards sind **von Hand in Grafana angelegt** (u. a. "Zahlungen / Stripe" und "Logs"), nicht
per Provisioning aus dem Repo. Sie liegen im Docker-Volume `grafana-data` und überleben Neustarts
und `docker compose down` - aber **nicht** `docker compose down -v`. Wer sie sichern oder ins Repo
übernehmen will: Dashboard → Export → "Export as JSON".

Alle Abfragen nutzen das Prometheus-Label `application="bookingssystem"` (aus
`management.metrics.tags.application`) bzw. die Loki-Labels `app` und `level` (siehe unten).

### API-Gesundheit (Prometheus)

| Panel | Visualisierung | Abfrage | Einstellungen | Wozu |
|---|---|---|---|---|
| Anfragen pro Sekunde je Endpunkt | Time series | `sum by (uri) (rate(http_server_requests_seconds_count{application="bookingssystem"}[5m]))` | Unit `requests/sec`, Legend `{{uri}}` | Nutzungsspitzen, meistgenutzte Endpunkte |
| Serverfehler (5xx) | Stat | `sum(rate(http_server_requests_seconds_count{application="bookingssystem", status=~"5.."}[5m]))` | Thresholds grün / ab `0.01` rot | Sollte praktisch immer 0 sein |
| Client-Fehler nach Status (1 h) | Table | `sum by (status, uri) (increase(http_server_requests_seconds_count{application="bookingssystem", status=~"4.."}[1h]))` | Type `Instant`, Format `Table` | Häufungen von 400/401/403/404/409 |
| Ø Antwortzeit je Endpunkt | Time series | `sum by (uri) (rate(http_server_requests_seconds_sum{application="bookingssystem"}[5m])) / sum by (uri) (rate(http_server_requests_seconds_count{application="bookingssystem"}[5m]))` | Unit `seconds`, Legend `{{uri}}` | Langsame Endpunkte (Checkout langsam → meist Stripe) |
| Langsamste Anfrage je Endpunkt | Bar gauge | `max by (uri) (http_server_requests_seconds_max{application="bookingssystem"})` | Unit `seconds`, grün / ab `1` gelb / ab `3` rot | Ausreißer, die im Durchschnitt untergehen |

Echte Perzentile (p95) sind nicht verfügbar - dafür müsste
`management.metrics.distribution.percentiles-histogram.http.server.requests=true` gesetzt werden.

### Zahlungen / Stripe (Prometheus + Loki)

| Panel | Visualisierung | Abfrage | Einstellungen | Wozu |
|---|---|---|---|---|
| Stripe-Webhook nach Status (1 h) | Bar chart | `sum by (status) (increase(http_server_requests_seconds_count{uri="/payment/stripe/webhook"}[1h]))` | **Type `Instant`, Format `Table`**, X Axis `status`, Legend `{{status}}` | `200` = verarbeitet; **`400` = Signatur ungültig** (`STRIPE_WEBHOOK_SECRET` passt nicht, siehe `docs/stripe-payments.md`) |
| Blockierte Zahlungsversuche (409) | Stat | `sum(increase(http_server_requests_seconds_count{uri="/payment/{id}/checkout-session", status="409"}[1h]))` | grün / ab `1` orange | Schon bezahlt oder Webhook ausstehend; viele 409 → Webhook-Problem |
| Stripe-Logs | Logs (Loki) | `{app="bookingssystem"} \|= "[stripe]"` | Timestamps, Wrap lines | Bestätigte Zahlungen, Warnungen, Doppelzahlungen |
| Doppelzahlungen (24 h) | Stat (Loki) | `sum(count_over_time({app="bookingssystem"} \|= "DUPLICATE PAYMENT" [24h]))` | No value `0`, grün / ab `1` rot | Jeder Fall: im Stripe-Dashboard erstatten, unter Verwaltung → Doppelzahlungen erledigen |
| Stripe nicht erreichbar | Logs (Loki) | `{app="bookingssystem", level="WARN"} \|= "could not be retrieved"` | wie Stripe-Logs | Netzwerk-/Stripe-Probleme beim Wiederverwenden einer Session |

Der Bar chart braucht zwingend eine **Instant**-Abfrage - mit `Range` zeichnet er einen Balken pro
Zeitpunkt statt einen pro Statuscode.

### Ressourcen (Prometheus)

| Panel | Visualisierung | Abfrage | Einstellungen | Wozu |
|---|---|---|---|---|
| Heap-Speicher | Time series | A: `sum(jvm_memory_used_bytes{application="bookingssystem", area="heap"})`, B: `sum(jvm_memory_max_bytes{application="bookingssystem", area="heap"})` | zwei Abfragen, Unit `bytes (IEC)`, Legend `belegt` / `maximum` | Steigende Untergrenze → Speicherleck |
| CPU-Auslastung | Gauge | `process_cpu_usage{application="bookingssystem"}` | Unit `Percent (0.0-1.0)`, grün / ab `0.7` gelb / ab `0.9` rot | Last |
| Datenbank-Verbindungen | Time series | A: `hikaricp_connections_active{application="bookingssystem"}`, B: `hikaricp_connections_pending{application="bookingssystem"}` | zwei Abfragen, Legend `aktiv` / `wartend` | Checkout hält einen Row-Lock während des Stripe-Aufrufs; `wartend` > 0 → Stripe oder DB langsam |
| Fehler-Logs pro Minute | Time series | `sum(rate(logback_events_total{application="bookingssystem", level="error"}[5m])) * 60` | Draw style `Bars` | Fehlertrend |

### Logs (Loki)

| Panel | Visualisierung | Abfrage | Wozu |
|---|---|---|---|
| Fehler-Logs | Logs | `{app="bookingssystem", level="ERROR"}` | Alle Fehler inkl. Stacktrace |
| Fehler zählen | Time series | `sum(count_over_time({app="bookingssystem", level="ERROR"}[5m]))` | Fehleranzahl je 5 Minuten direkt aus Loki |

Einzelsuche (z. B. nach einer Buchungs- oder Zahlungs-ID) bewusst ohne eigenes Panel, direkt unter
**Explore**: `{app="bookingssystem"} |= "<ID>"`.

**"No data" ist bei den Log-Panels oft normal:** Das Backend loggt erfolgreiche Anfragen nicht, nur
Start, Warnungen, Fehler und Stripe-Ereignisse. Fehler-Logs und Doppelzahlungen sollen leer sein.

## Wie die Verbindung funktioniert

### Metriken: Backend → Prometheus (Pull)

- `spring-boot-starter-actuator` + `micrometer-registry-prometheus` (siehe `pom.xml`) exponieren
  `/actuator/prometheus` im Prometheus-Textformat.
- `application.yml` gibt zusätzlich nur `health`, `info` und `prometheus` frei
  (`management.endpoints.web.exposure.include`) - bewusst nicht der volle `/actuator/**`-Umfang
  (`env`, `beans`, ...), der Konfigurationsdetails preisgeben würde.
- `SecurityConfig` erlaubt genau diese drei Pfade ohne Bearer-Token (`permitAll()`) - Prometheus
  hat keinen JWT zum Mitschicken. Jeder andere `/actuator/*`-Pfad bleibt hinter der normalen
  Authentifizierung.
- `monitoring/prometheus.yml` lässt Prometheus alle 15s `backend:8080/actuator/prometheus`
  abfragen (Docker-interner Service-Name, kein `localhost`).

### Logs: Backend → Loki (Push)

- `com.github.loki4j:loki-logback-appender` (in `pom.xml`) ist ein Logback-Appender, der Logs
  direkt über Lokis HTTP-Push-API sendet - `bookingssystem/src/main/resources/logback-spring.xml`
  konfiguriert ihn zusätzlich zum normalen Konsolen-Appender (`docker logs booking-backend` zeigt
  also weiterhin alles wie bisher).
- Ziel-URL kommt aus `LOKI_URL` (docker-compose.yml, Default `http://loki:3100/loki/api/v1/push`)
  über `loki.url` in `application.yml`.
- Label `level` (aus `%level`) + `app=bookingssystem` - bewusst wenige, kardinalitätsarme Labels;
  alles andere (Thread, Logger, Nachricht, Stacktrace) bleibt als durchsuchbarer Log-Text
  erhalten, wird aber nicht als Label indiziert (Loki-Best-Practice, sonst explodiert der Index).
- Der Appender ist intern non-blocking/gepuffert: ist Loki nicht erreichbar (z. B. `docker
  compose up -d` ohne `--profile monitoring`), blockiert oder crasht das Backend nicht - Logs
  gehen für dieses Fenster nur nicht nach Loki raus, die Konsolen-Logs sind unberührt. Gleiches
  Muster wie bei `OPENAI_API_KEY`/Supabase S3: optionale Integration, App funktioniert auch ohne.

### Versionswahl

`loki-logback-appender:2.0.3`, nicht das neuere 2.1.x - 2.1.x verlangt Logback 1.6.x, Spring Boot
3.5 bringt aber Logback 1.5.x mit (`spring-boot-dependencies` BOM). 2.0.x ist für Logback 1.5.x
gebaut und passt zur aktuellen Spring-Boot-Version.

## Was noch fehlt (bewusst nicht gebaut)

- Dashboards nicht im Repo: Sie sind von Hand in Grafana angelegt (siehe "Dashboards") und nicht
  als JSON unter `monitoring/grafana/provisioning/` hinterlegt - eine frische Grafana-Instanz (oder
  `docker compose down -v`) startet ohne sie.
- Kein Alerting (Prometheus Alertmanager oder Grafana Alerting) konfiguriert. Sinnvolle erste
  Regeln, falls gewünscht:
  - **Doppelzahlung erkannt** (Loki): `sum(count_over_time({app="bookingssystem"} |= "DUPLICATE PAYMENT" [5m])) > 0`, sofort.
  - **Stripe-Webhook-Signatur falsch** (Prometheus): `sum(increase(http_server_requests_seconds_count{uri="/payment/stripe/webhook", status="400"}[15m])) > 0`, sofort.
  - **Serverfehler** (Prometheus): 5xx-Rate > 0 für 5 Minuten.

  Für Benachrichtigungen per E-Mail fehlt Grafana ein SMTP-Server (nicht in `docker-compose.yml`
  konfiguriert); ohne SMTP gehen z. B. Discord-/Slack-/Telegram-Webhooks als Contact Point.
- Kein Pro-Nutzer-/Pro-Request-Tracing (kein Micrometer Tracing/OpenTelemetry) - nur Metriken +
  Logs, keine verteilten Traces. Für dieses Projekt (ein Backend, kein Microservice-Mesh) bringt
  Tracing aktuell wenig zusätzlichen Wert gegenüber Metriken + Logs.
- Frontend (Next.js) ist nicht angebunden - nur das Spring-Boot-Backend liefert Metriken/Logs an
  diesen Stack.
