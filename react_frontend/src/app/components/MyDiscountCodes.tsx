"use client";

import React, { useEffect, useState } from "react";
import { fetchMyDiscountCodes, type MyDiscountCode } from "../api/discountCode.api";
import { formatLocalDate } from "../lib/formatDate";
import { Card, Badge, Button, Alert } from "./ui";

const currency = new Intl.NumberFormat("de-DE", { style: "currency", currency: "EUR" });

function formatValue(c: MyDiscountCode): string {
  return c.type === "PERCENT" ? `${c.value} %` : currency.format(c.value);
}

type Result = { key: number; codes: MyDiscountCode[]; error: boolean };

export default function MyDiscountCodes({ reloadKey = 0 }: { reloadKey?: number }) {
  const [result, setResult] = useState<Result | null>(null);
  const [copiedCode, setCopiedCode] = useState<string | null>(null);
  const [copyError, setCopyError] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    fetchMyDiscountCodes()
      .then((codes) => {
        if (!cancelled) setResult({ key: reloadKey, codes, error: false });
      })
      .catch((err) => {
        console.error("Fehler beim Laden der Rabattcodes:", err);
        if (!cancelled) setResult({ key: reloadKey, codes: [], error: true });
      });
    return () => {
      cancelled = true;
    };
  }, [reloadKey]);

  const loading = result === null;
  const codes = result?.codes ?? [];

  const handleCopy = async (code: string) => {
    setCopyError(null);
    try {
      await navigator.clipboard.writeText(code);
      setCopiedCode(code);
      setTimeout(() => setCopiedCode((prev) => (prev === code ? null : prev)), 2000);
    } catch (err) {
      console.error("Kopieren fehlgeschlagen:", err);
      setCopyError("Code konnte nicht kopiert werden. Bitte manuell markieren und kopieren.");
    }
  };

  return (
    <div>
      <h2 className="text-lg font-bold mb-2">Meine Rabattcodes</h2>
      <p className="text-sm text-text-muted mb-4">Pro Buchung kann ein Rabattcode eingelöst werden.</p>

      {loading && <p className="text-text-muted text-sm">Lädt...</p>}
      {!loading && result?.error && (
        <Alert variant="danger">Rabattcodes konnten nicht geladen werden.</Alert>
      )}
      {copyError && (
        <div className="mb-4">
          <Alert variant="danger">{copyError}</Alert>
        </div>
      )}
      {!loading && !result?.error && codes.length === 0 && (
        <p className="text-text-muted text-sm">Du hast aktuell keine persönlichen Rabattcodes.</p>
      )}

      <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-4">
        {codes.map((c) => (
          <Card key={c.code}>
            <div className="flex items-start justify-between gap-2 mb-2">
              <span className="font-mono text-lg font-bold tracking-wider break-all">{c.code}</span>
              <Badge variant={c.status === "ACTIVE" ? "success" : "info"}>
                {c.status === "ACTIVE" ? "Gültig" : `Gültig ab ${formatLocalDate(c.validFrom)}`}
              </Badge>
            </div>
            <p className="text-sm font-semibold text-primary">{formatValue(c)} Rabatt</p>
            <p className="text-sm text-text-muted">
              Gültig: {formatLocalDate(c.validFrom)} – {formatLocalDate(c.validUntil)}
            </p>
            <Button
              type="button"
              variant="secondary"
              className="mt-3 text-xs py-2"
              onClick={() => handleCopy(c.code)}
            >
              {copiedCode === c.code ? "Kopiert" : "Kopieren"}
            </Button>
          </Card>
        ))}
      </div>
    </div>
  );
}
