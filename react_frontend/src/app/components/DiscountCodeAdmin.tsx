"use client";

import React, { useEffect, useState } from "react";
import {
  fetchDiscountCodes,
  createDiscountCode,
  deleteDiscountCode,
  type DiscountCode,
  type DiscountType,
  type DiscountCodeStatus,
} from "../api/discountCode.api";
import { extractErrorMessage } from "../api/apiClient";
import { formatLocalDate } from "../lib/formatDate";
import { Card, Button, TextInput, Select, Badge, Alert, ConfirmDialog } from "./ui";

const TYPES: DiscountType[] = ["PERCENT", "ABSOLUTE"];

type BadgeVariant = "success" | "info" | "neutral" | "pending";

const STATUS_BADGE: Record<DiscountCodeStatus, { label: string; variant: BadgeVariant }> = {
  ACTIVE: { label: "Aktiv", variant: "success" },
  SCHEDULED: { label: "Geplant", variant: "info" },
  EXPIRED: { label: "Abgelaufen", variant: "neutral" },
  INACTIVE: { label: "Inaktiv", variant: "neutral" },
  CONSUMED: { label: "Eingelöst", variant: "pending" },
};

const STATUS_FILTERS: { value: DiscountCodeStatus | "ALL"; label: string }[] = [
  { value: "ALL", label: "Alle" },
  { value: "ACTIVE", label: "Aktiv" },
  { value: "SCHEDULED", label: "Geplant" },
  { value: "EXPIRED", label: "Abgelaufen" },
  { value: "CONSUMED", label: "Eingelöst" },
  { value: "INACTIVE", label: "Inaktiv" },
];

const consumedFormatter = new Intl.DateTimeFormat("de-DE", {
  day: "2-digit",
  month: "2-digit",
  year: "numeric",
  hour: "2-digit",
  minute: "2-digit",
});

export default function DiscountCodeAdmin() {
  const [codes, setCodes] = useState<DiscountCode[]>([]);
  const [error, setError] = useState<string | null>(null);

  const [code, setCode] = useState("");
  const [type, setType] = useState<DiscountType>("PERCENT");
  const [value, setValue] = useState<number | "">("");
  const [validFrom, setValidFrom] = useState("");
  const [validUntil, setValidUntil] = useState("");
  const [customerEmail, setCustomerEmail] = useState("");
  const [statusFilter, setStatusFilter] = useState<DiscountCodeStatus | "ALL">("ALL");
  const [onlyCustomerBound, setOnlyCustomerBound] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [deleteError, setDeleteError] = useState<string | null>(null);
  const [pendingDeleteId, setPendingDeleteId] = useState<string | null>(null);

  const loadCodes = async () => {
    try {
      setError(null);
      const data = await fetchDiscountCodes();
      setCodes(data);
    } catch (err) {
      console.error("Fehler beim Laden der Rabattcodes:", err);
      setError("Rabattcodes konnten nicht geladen werden.");
    }
  };

  useEffect(() => {
    loadCodes();
  }, []);

  const handleCreate = async (e: React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    setFormError(null);

    if (!code || value === "" || value <= 0 || !validFrom || !validUntil) {
      setFormError("Bitte alle Felder korrekt ausfüllen.");
      return;
    }

    setSubmitting(true);
    try {
      const trimmedEmail = customerEmail.trim();
      await createDiscountCode({
        code,
        type,
        value,
        validFrom,
        validUntil,
        active: true,
        ...(trimmedEmail ? { customerEmail: trimmedEmail } : {}),
      });
      setCode("");
      setCustomerEmail("");
      setValue("");
      setValidFrom("");
      setValidUntil("");
      await loadCodes();
    } catch (err) {
      console.error("Fehler beim Erstellen des Rabattcodes:", err);
      setFormError(extractErrorMessage(err, "Rabattcode konnte nicht erstellt werden."));
    } finally {
      setSubmitting(false);
    }
  };

  const handleDelete = async () => {
    if (!pendingDeleteId) return;
    setDeleteError(null);

    try {
      await deleteDiscountCode(pendingDeleteId);
      setCodes((prev) => prev.filter((c) => c.id !== pendingDeleteId));
    } catch (err) {
      console.error("Fehler beim Löschen des Rabattcodes:", err);
      setDeleteError(extractErrorMessage(err, "Rabattcode konnte nicht gelöscht werden."));
    } finally {
      setPendingDeleteId(null);
    }
  };

  const filteredCodes = codes.filter(
    (c) =>
      (statusFilter === "ALL" || c.status === statusFilter) &&
      (!onlyCustomerBound || c.customerId !== null)
  );

  return (
    <div className="grid gap-6">
      <Card>
        <h2 className="text-lg font-bold mb-4">Rabattcode erstellen</h2>

        <form onSubmit={handleCreate} className="grid gap-4 sm:grid-cols-2">
          <TextInput label="Code" value={code} onChange={(e) => setCode(e.target.value.toUpperCase())} />

          <Select label="Typ" value={type} onChange={(e) => setType(e.target.value as DiscountType)}>
            {TYPES.map((t) => (
              <option key={t} value={t}>
                {t === "PERCENT" ? "Prozent" : "Fester Betrag"}
              </option>
            ))}
          </Select>

          <TextInput
            label={type === "PERCENT" ? "Wert (%)" : "Wert (€)"}
            type="number"
            min={0}
            step="0.01"
            value={value}
            onChange={(e) => setValue(e.target.value === "" ? "" : Number(e.target.value))}
          />

          <TextInput
            label="Kunde (E-Mail, optional)"
            type="email"
            placeholder="leer = allgemeiner Code"
            value={customerEmail}
            onChange={(e) => setCustomerEmail(e.target.value)}
          />

          <TextInput
            label="Gültig ab"
            type="date"
            value={validFrom}
            onChange={(e) => setValidFrom(e.target.value)}
          />

          <TextInput
            label="Gültig bis"
            type="date"
            value={validUntil}
            onChange={(e) => setValidUntil(e.target.value)}
          />

          <div className="sm:col-span-2 grid gap-3">
            {formError && <Alert variant="danger">{formError}</Alert>}
            <Button type="submit" disabled={submitting} className="w-full sm:w-auto justify-self-start">
              {submitting ? "Speichert..." : "Rabattcode erstellen"}
            </Button>
          </div>
        </form>
      </Card>

      <div>
        <h2 className="text-lg font-bold mb-4">Rabattcodes</h2>
        {error && <Alert variant="danger">{error}</Alert>}
        {deleteError && (
          <div className="mb-4">
            <Alert variant="danger">{deleteError}</Alert>
          </div>
        )}

        <div className="flex flex-wrap items-end gap-4 mb-4">
          <div className="w-full sm:w-56">
            <Select
              label="Status"
              value={statusFilter}
              onChange={(e) => setStatusFilter(e.target.value as DiscountCodeStatus | "ALL")}
            >
              {STATUS_FILTERS.map((f) => (
                <option key={f.value} value={f.value}>
                  {f.label}
                </option>
              ))}
            </Select>
          </div>
          <label className="flex items-center gap-2 text-sm text-text-secondary pb-2.5">
            <input
              type="checkbox"
              checked={onlyCustomerBound}
              onChange={(e) => setOnlyCustomerBound(e.target.checked)}
            />
            nur kundengebundene
          </label>
        </div>

        {codes.length === 0 && !error && (
          <p className="text-text-muted text-sm">Keine Rabattcodes vorhanden.</p>
        )}
        {codes.length > 0 && filteredCodes.length === 0 && (
          <p className="text-text-muted text-sm">Keine Rabattcodes für diesen Filter.</p>
        )}

        <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-4">
          {filteredCodes.map((c) => {
            const badge = STATUS_BADGE[c.status];
            return (
              <Card key={c.id}>
                <div className="flex items-start justify-between gap-2 mb-2">
                  <h3 className="font-semibold break-all">{c.code}</h3>
                  <Badge variant={badge.variant}>{badge.label}</Badge>
                </div>
                <p className="text-sm text-text-secondary">
                  {c.type === "PERCENT" ? `${c.value}%` : `${c.value} €`} Rabatt
                </p>
                <p className="text-sm text-text-muted">
                  Gültig: {formatLocalDate(c.validFrom)} – {formatLocalDate(c.validUntil)}
                </p>
                {(c.customerEmail || c.customerName) && (
                  <p className="text-sm text-text-secondary mt-1 break-words">
                    Kunde: {c.customerName ? `${c.customerName} ` : ""}
                    {c.customerEmail && (c.customerName ? `(${c.customerEmail})` : c.customerEmail)}
                  </p>
                )}
                {c.status === "CONSUMED" && (
                  <p className="text-sm text-text-muted mt-1">
                    Eingelöst{c.consumedAt ? ` am ${consumedFormatter.format(new Date(c.consumedAt))}` : ""}
                    {c.consumedByBookingId ? ` (Buchung ${c.consumedByBookingId.slice(0, 8)})` : ""}
                  </p>
                )}
                {c.status !== "CONSUMED" && (
                  <button
                    onClick={() => setPendingDeleteId(c.id)}
                    className="text-sm font-medium text-danger hover:text-danger/80 transition-colors mt-2"
                  >
                    Löschen
                  </button>
                )}
              </Card>
            );
          })}
        </div>
      </div>

      <ConfirmDialog
        open={pendingDeleteId !== null}
        title="Rabattcode löschen"
        message="Rabattcode wirklich löschen?"
        confirmLabel="Löschen"
        onConfirm={handleDelete}
        onCancel={() => setPendingDeleteId(null)}
      />
    </div>
  );
}
