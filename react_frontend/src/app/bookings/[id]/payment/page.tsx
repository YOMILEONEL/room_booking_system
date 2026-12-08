"use client";

import * as React from "react";
import { useParams, useRouter, useSearchParams } from "next/navigation";
import { useSession } from "next-auth/react";
import Link from "next/link";
import NavBar from "../../../components/NavBar";
import Footer from "../../../components/Footer";
import { fetchBooking, type Booking } from "../../../api/booking.api";
import { createCheckoutSession } from "../../../api/payment.api";
import { extractErrorMessage } from "../../../api/apiClient";
import { formatLocalDate } from "../../../lib/formatDate";
import { Card, Button, Alert } from "../../../components/ui";

const currency = new Intl.NumberFormat("de-DE", { style: "currency", currency: "EUR" });

const POLL_INTERVAL_MS = 2000;
const POLL_TIMEOUT_MS = 30000;

const secondaryLinkClass =
  "inline-flex items-center justify-center px-4 py-2.5 rounded-xl font-semibold text-sm border border-border-subtle text-text-secondary hover:text-text-primary hover:bg-black/[0.04] transition-colors";

function PaymentContent({ bookingId }: { bookingId: string }) {
  const { status } = useSession();
  const router = useRouter();
  const searchParams = useSearchParams();
  const paymentParam = searchParams.get("payment");

  const [version, setVersion] = React.useState(0);
  const [result, setResult] = React.useState<{
    id: string;
    booking: Booking | null;
    error: boolean;
  } | null>(null);
  const [pollTimedOut, setPollTimedOut] = React.useState(false);
  const [starting, setStarting] = React.useState(false);
  const [checkoutError, setCheckoutError] = React.useState<string | null>(null);

  React.useEffect(() => {
    if (status === "unauthenticated") {
      router.push("/login");
    }
  }, [status, router]);

  React.useEffect(() => {
    if (status !== "authenticated") return;
    let cancelled = false;

    fetchBooking(bookingId)
      .then((booking) => {
        if (!cancelled) setResult({ id: bookingId, booking, error: false });
      })
      .catch((err) => {
        console.error("Fehler beim Laden der Buchung:", err);
        if (cancelled) return;
        // A failed poll keeps the booking we already have; only the first load reports an error.
        setResult((prev) =>
          prev?.id === bookingId && prev.booking ? prev : { id: bookingId, booking: null, error: true }
        );
      });

    return () => {
      cancelled = true;
    };
  }, [bookingId, status, version]);

  const loading = result?.id !== bookingId;
  const booking = !loading ? result?.booking ?? null : null;
  const loadFailed = !loading && (result?.error === true || !booking);
  const payment = booking?.payment ?? null;
  const isPaid = payment?.status === "PAID";
  const isPending = payment?.status === "PENDING";
  const waitingForConfirmation = paymentParam === "success" && isPending && !pollTimedOut;

  React.useEffect(() => {
    if (!waitingForConfirmation) return;
    const interval = setInterval(() => setVersion((v) => v + 1), POLL_INTERVAL_MS);
    const timeout = setTimeout(() => setPollTimedOut(true), POLL_TIMEOUT_MS);
    return () => {
      clearInterval(interval);
      clearTimeout(timeout);
    };
  }, [waitingForConfirmation]);

  const handlePay = async () => {
    if (!payment) return;
    setCheckoutError(null);
    setStarting(true);
    try {
      const { url } = await createCheckoutSession(payment.id);
      window.location.href = url;
    } catch (err) {
      console.error("Fehler beim Starten der Zahlung:", err);
      setCheckoutError(extractErrorMessage(err, "Die Zahlung konnte nicht gestartet werden."));
      setStarting(false);
    }
  };

  if (status === "loading" || status === "unauthenticated") {
    return (
      <div className="flex justify-center mt-24">
        <p className="text-text-muted">Lädt...</p>
      </div>
    );
  }

  return (
    <div className="max-w-xl mx-auto px-4 sm:px-6 py-8 grid gap-6">
      <h1 className="text-xl font-bold">Zahlung</h1>

      {loading && <p className="text-text-muted text-sm">Lädt...</p>}

      {loadFailed && (
        <Card>
          <div className="grid gap-4">
            <Alert variant="danger">Buchung nicht gefunden.</Alert>
            <Link href="/profile" className={`${secondaryLinkClass} justify-self-start`}>
              Zum Profil
            </Link>
          </div>
        </Card>
      )}

      {booking && (
        <Card>
          <div className="grid gap-4">
            {isPaid && (
              <Alert variant="success">
                <span className="font-bold">Buchung bezahlt.</span> Vielen Dank, deine Zahlung ist eingegangen.
              </Alert>
            )}

            <div className="grid gap-1.5 text-sm">
              <p className="text-text-secondary">
                <span className="font-semibold text-text-primary">Raum:</span> {booking.room?.name ?? "–"}
              </p>
              <p className="text-text-secondary">
                <span className="font-semibold text-text-primary">Zeitraum:</span>{" "}
                {formatLocalDate(booking.startTime)} – {formatLocalDate(booking.endTime)}
              </p>
              {payment && (
                <p className="text-text-secondary">
                  <span className="font-semibold text-text-primary">Betrag:</span>{" "}
                  {currency.format(payment.amount)}
                </p>
              )}
              {payment?.appliedDiscountCode && (
                <p className="text-text-secondary">
                  <span className="font-semibold text-text-primary">Rabattcode:</span>{" "}
                  {payment.appliedDiscountCode}
                </p>
              )}
            </div>

            {isPaid && (
              <Link href="/profile" className={`${secondaryLinkClass} justify-self-start`}>
                Zu meinen Buchungen
              </Link>
            )}

            {isPending && waitingForConfirmation && (
              <Alert variant="info">Zahlung wird bestätigt …</Alert>
            )}

            {isPending && paymentParam === "success" && pollTimedOut && (
              <>
                <Alert variant="info">
                  Die Bestätigung dauert länger als erwartet. Prüfe den Status in deinem Profil.
                </Alert>
                <Link href="/profile" className={`${secondaryLinkClass} justify-self-start`}>
                  Zu meinen Buchungen
                </Link>
              </>
            )}

            {isPending && paymentParam !== "success" && (
              <>
                {paymentParam === "cancelled" && (
                  <Alert variant="danger">Zahlung abgebrochen oder nicht abgeschlossen</Alert>
                )}
                {checkoutError && (
                  <Alert variant="danger">
                    {checkoutError} Deine Buchung ist gespeichert, du kannst später im Profil bezahlen.
                  </Alert>
                )}
                <div className="flex flex-wrap gap-3">
                  <Button type="button" onClick={handlePay} disabled={starting}>
                    {starting ? "Weiterleitung..." : "Jetzt bezahlen"}
                  </Button>
                  <Link href="/profile" className={secondaryLinkClass}>
                    Später bezahlen
                  </Link>
                </div>
                <p className="text-xs text-text-muted">
                  Du kannst die Zahlung jederzeit unter Profil → Meine Buchungen nachholen.
                </p>
              </>
            )}
          </div>
        </Card>
      )}
    </div>
  );
}

export default function BookingPaymentPage() {
  const { id } = useParams<{ id: string }>();

  return (
    <div>
      <NavBar />
      <React.Suspense
        fallback={
          <div className="flex justify-center mt-24">
            <p className="text-text-muted">Lädt...</p>
          </div>
        }
      >
        <PaymentContent bookingId={id} />
      </React.Suspense>
      <Footer />
    </div>
  );
}
