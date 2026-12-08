"use client";

import * as React from "react";
import {
  fetchDuplicatePayments,
  resolveDuplicatePayment,
  type DuplicatePayment,
} from "../../api/payment.api";
import { extractErrorMessage } from "../../api/apiClient";
import { Card, Button, Badge, Alert, ConfirmDialog, Select } from "../../components/ui";

const currency = new Intl.NumberFormat("de-DE", { style: "currency", currency: "EUR" });
const dateTime = new Intl.DateTimeFormat("de-DE", { dateStyle: "medium", timeStyle: "short" });

function formatDateTime(iso: string): string {
  const d = new Date(iso);
  return Number.isNaN(d.getTime()) ? iso : dateTime.format(d);
}

function shorten(value: string): string {
  return value.length > 24 ? `${value.slice(0, 12)}…${value.slice(-8)}` : value;
}

function CopyableId({ label, value }: { label: string; value: string | null }) {
  const [copied, setCopied] = React.useState(false);

  if (!value) {
    return (
      <p className="text-text-secondary">
        <span className="font-semibold text-text-primary">{label}:</span> –
      </p>
    );
  }

  const handleCopy = async () => {
    try {
      await navigator.clipboard.writeText(value);
      setCopied(true);
      setTimeout(() => setCopied(false), 1500);
    } catch (err) {
      console.error("Kopieren fehlgeschlagen:", err);
    }
  };

  return (
    <p className="text-text-secondary flex flex-wrap items-center gap-2">
      <span className="font-semibold text-text-primary">{label}:</span>
      <span className="font-mono text-xs break-all" title={value}>
        {shorten(value)}
      </span>
      <button
        type="button"
        onClick={handleCopy}
        className="text-xs font-semibold text-primary hover:underline"
      >
        {copied ? "Kopiert" : "Kopieren"}
      </button>
    </p>
  );
}

type Result = { version: number; items: DuplicatePayment[]; error: string | null };

export default function AdminDuplicatePaymentsPage() {
  const [version, setVersion] = React.useState(0);
  const [result, setResult] = React.useState<Result | null>(null);
  const [filter, setFilter] = React.useState<"open" | "all">("open");
  const [toResolve, setToResolve] = React.useState<DuplicatePayment | null>(null);
  const [resolving, setResolving] = React.useState(false);
  const [actionError, setActionError] = React.useState<string | null>(null);

  React.useEffect(() => {
    let cancelled = false;
    fetchDuplicatePayments()
      .then((items) => {
        if (!cancelled) setResult({ version, items, error: null });
      })
      .catch((err) => {
        console.error("Fehler beim Laden der Doppelzahlungen:", err);
        if (!cancelled) {
          setResult({
            version,
            items: [],
            error: extractErrorMessage(err, "Doppelzahlungen konnten nicht geladen werden."),
          });
        }
      });
    return () => {
      cancelled = true;
    };
  }, [version]);

  const loading = result?.version !== version;
  const items = !loading && result ? result.items : [];
  const loadError = !loading && result ? result.error : null;
  const visible = filter === "open" ? items.filter((d) => !d.resolvedAt) : items;

  const handleResolve = async () => {
    if (!toResolve) return;
    setResolving(true);
    setActionError(null);
    try {
      const updated = await resolveDuplicatePayment(toResolve.id);
      setResult((prev) =>
        prev ? { ...prev, items: prev.items.map((d) => (d.id === updated.id ? updated : d)) } : prev
      );
      setToResolve(null);
    } catch (err) {
      console.error("Fehler beim Markieren der Doppelzahlung:", err);
      setActionError(extractErrorMessage(err, "Die Doppelzahlung konnte nicht aktualisiert werden."));
      setToResolve(null);
    } finally {
      setResolving(false);
    }
  };

  return (
    <div className="grid gap-4">
      <div>
        <h1 className="text-xl font-bold mb-2">Doppelzahlungen</h1>
        <p className="text-sm text-text-secondary">
          Hier erscheinen Buchungen, die ein Kunde zweimal über Stripe bezahlt hat. Erstatte die
          zweite Zahlung zuerst im Stripe-Dashboard und markiere den Eintrag danach hier als
          erledigt.
        </p>
      </div>

      <div className="flex flex-wrap items-end gap-3">
        <Select
          label="Filter"
          value={filter}
          onChange={(e) => setFilter(e.target.value as "open" | "all")}
        >
          <option value="open">Offen</option>
          <option value="all">Alle</option>
        </Select>
        <Button variant="secondary" onClick={() => setVersion((v) => v + 1)} disabled={loading}>
          Aktualisieren
        </Button>
      </div>

      {actionError && <Alert variant="danger">{actionError}</Alert>}
      {loadError && <Alert variant="danger">{loadError}</Alert>}
      {loading && <p className="text-text-muted text-sm">Lädt...</p>}

      {!loading && !loadError && visible.length === 0 && (
        <p className="text-text-muted text-sm">
          {filter === "open" ? "Keine offenen Doppelzahlungen." : "Keine Doppelzahlungen erfasst."}
        </p>
      )}

      {visible.map((d) => (
        <Card key={d.id} className="!p-4 sm:!p-6">
          <div className="grid gap-3 text-sm">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex flex-wrap items-center gap-2">
                {d.resolvedAt ? (
                  <Badge variant="success">Erledigt</Badge>
                ) : (
                  <Badge variant="pending">Offen</Badge>
                )}
                <span className="text-text-muted">Erkannt am {formatDateTime(d.detectedAt)}</span>
              </div>
              <span className="font-bold text-base">{currency.format(d.amount)}</span>
            </div>

            <div className="grid gap-1.5 sm:grid-cols-2">
              <p className="text-text-secondary">
                <span className="font-semibold text-text-primary">Kunde:</span>{" "}
                {d.customerName ?? "–"}
                {d.customerEmail ? ` (${d.customerEmail})` : ""}
              </p>
              <p className="text-text-secondary">
                <span className="font-semibold text-text-primary">Raum:</span> {d.roomName ?? "–"}
              </p>
            </div>

            <div className="grid gap-1.5">
              <CopyableId label="PaymentIntent" value={d.stripePaymentIntentId} />
              <CopyableId label="Session" value={d.stripeSessionId} />
            </div>

            {d.resolvedAt ? (
              <p className="text-text-muted">Erledigt am {formatDateTime(d.resolvedAt)}</p>
            ) : (
              <div>
                <Button
                  variant="secondary"
                  onClick={() => {
                    setActionError(null);
                    setToResolve(d);
                  }}
                >
                  Als erstattet markieren
                </Button>
              </div>
            )}
          </div>
        </Card>
      ))}

      <ConfirmDialog
        open={toResolve !== null}
        title="Als erstattet markieren"
        message="Hast du die Zahlung im Stripe-Dashboard erstattet?"
        confirmLabel={resolving ? "Speichert..." : "Ja, erstattet"}
        onConfirm={handleResolve}
        onCancel={() => {
          if (!resolving) setToResolve(null);
        }}
      />
    </div>
  );
}
