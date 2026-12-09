"use client";

import React, { useEffect, useState } from "react";
import { useSession } from "next-auth/react";
import { fetchBookings, deleteBooking, type Booking } from "../api/booking.api";
import { createCheckoutSession } from "../api/payment.api";
import { fetchInvoicePdf } from "../api/invoice.api";
import { extractErrorMessage } from "../api/apiClient";
import { roomImages, defaultRoomImage } from "../lib/roomImages";
import { formatLocalDate } from "../lib/formatDate";
import { Card, Badge, Button, Alert, ConfirmDialog } from "./ui";

const currency = new Intl.NumberFormat("de-DE", { style: "currency", currency: "EUR" });

const BookingTable: React.FC<{ onBookingDeleted?: () => void }> = ({ onBookingDeleted }) => {
  const { data: session } = useSession();
  const userId = session?.user?.id ?? null;
  const isAdmin = session?.user?.role === "ADMIN";

  const [bookings, setBookings] = useState<Booking[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [confirmingId, setConfirmingId] = useState<string | null>(null);
  const [downloadingId, setDownloadingId] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const [pendingDeleteId, setPendingDeleteId] = useState<string | null>(null);

  const getBookingStatus = (
    start: string,
    end: string
  ): "Zukünftig" | "Laufend" | "Abgelaufen" => {
    // Reiner Kalendertag-Vergleich als "YYYY-MM-DD"-Strings (wie vom Backend als LocalDate
    // geliefert) statt über Date-Objekte: new Date("2026-08-08") wird als UTC-Mitternacht
    // geparst, setHours(0,0,0,0) schnappt das anschließend auf lokale Mitternacht - westlich
    // von UTC verschiebt das Start/Ende um einen Tag zurück und zeigt laufende Buchungen
    // fälschlich als abgelaufen. LocalDate kennt keine Zeitzone, also bleiben wir konsequent
    // bei reinen Kalendertagen.
    const now = new Date();
    const today = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, "0")}-${String(now.getDate()).padStart(2, "0")}`;

    if (today < start) return "Zukünftig";
    if (today > end) return "Abgelaufen";
    return "Laufend";
  };

  const loadBookings = async () => {
    if (!userId) return;
    setLoading(true);
    setError(null);
    try {
      const data = await fetchBookings();
      setBookings(data);
    } catch (err) {
      console.error(err);
      setError("Buchungen konnten nicht geladen werden.");
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    loadBookings();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [userId]);

  const handleDeleteBooking = async () => {
    if (!userId || !pendingDeleteId) return;
    setActionError(null);

    try {
      await deleteBooking(pendingDeleteId);
      setBookings((prev) => prev.filter((b) => b.bookingId !== pendingDeleteId));
      onBookingDeleted?.();
    } catch (err) {
      console.error(err);
      setActionError(extractErrorMessage(err, "Fehler beim Löschen"));
    } finally {
      setPendingDeleteId(null);
    }
  };

  const handleDownloadInvoice = async (booking: Booking) => {
    setDownloadingId(booking.bookingId);
    try {
      const blob = await fetchInvoicePdf(booking.bookingId);
      const url = URL.createObjectURL(blob);
      const link = document.createElement("a");
      link.href = url;
      link.download = `Rechnung-${booking.room?.name ?? booking.bookingId}.pdf`;
      // The link must be in the DOM for .click() to reliably trigger a download in Firefox
      // (Chrome tolerates a detached element, Firefox doesn't). Revoking the object URL is
      // deferred too - doing it synchronously right after click() can race the browser actually
      // starting the download (docs/code-review.md, 6.6).
      document.body.appendChild(link);
      link.click();
      document.body.removeChild(link);
      setTimeout(() => URL.revokeObjectURL(url), 1000);
    } catch (err) {
      console.error(err);
      setActionError(extractErrorMessage(err, "Rechnung konnte nicht heruntergeladen werden."));
    } finally {
      setDownloadingId(null);
    }
  };

  const handlePayNow = async (paymentId: string) => {
    setConfirmingId(paymentId);
    setActionError(null);
    try {
      const { url } = await createCheckoutSession(paymentId);
      window.location.href = url;
    } catch (err) {
      console.error(err);
      setActionError(extractErrorMessage(err, "Bezahlvorgang konnte nicht gestartet werden."));
      setConfirmingId(null);
    }
    // No `finally` resetting confirmingId on success - the browser is about to navigate away to
    // Stripe, so there's no more UI here to un-disable.
  };

  if (loading) return <p className="text-text-muted text-sm">Lädt...</p>;
  if (error) return <Alert variant="danger">{error}</Alert>;
  if (bookings.length === 0)
    return <p className="text-text-muted text-sm">Keine Buchungen vorhanden.</p>;

  return (
    <div>
      <h2 className="text-lg font-bold mb-4">
        {isAdmin ? "Alle Buchungen" : "Meine Buchungen"}
      </h2>

      {actionError && (
        <div className="mb-4">
          <Alert variant="danger">{actionError}</Alert>
        </div>
      )}

      <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-4">
        {bookings.map((booking) => {
          const { room, user, startTime, endTime, payment } = booking;
          const status = getBookingStatus(startTime, endTime);
          const canDelete = status !== "Laufend" && payment?.status !== "PAID";
          const imageSrc = room?.imageUrl ?? (room?.name ? roomImages[room.name] : undefined) ?? defaultRoomImage;

          return (
            <Card key={booking.bookingId} className="p-0 overflow-hidden flex flex-col">
              <img src={imageSrc} alt={room?.name} className="w-full h-36 object-cover" />

              <div className="p-4 flex-1 flex flex-col gap-2">
                <div className="flex items-start justify-between gap-2">
                  <h3 className="font-semibold">{room?.name}</h3>
                  {canDelete && (
                    <button
                      onClick={() => setPendingDeleteId(booking.bookingId)}
                      className="text-xs font-medium text-danger hover:text-danger/80 transition-colors"
                    >
                      Löschen
                    </button>
                  )}
                </div>

                <p className="text-sm text-text-secondary">Standort: {room?.location}</p>
                {isAdmin && (
                  <p className="text-sm text-text-secondary">
                    Von: {user?.email} ({user?.role})
                  </p>
                )}
                <p className="text-sm text-text-secondary">
                  Zeitraum: {formatLocalDate(startTime)} – {formatLocalDate(endTime)}
                </p>

                <div className="flex flex-wrap items-center gap-2 mt-1">
                  <Badge
                    variant={
                      status === "Laufend" ? "success" : status === "Zukünftig" ? "info" : "neutral"
                    }
                  >
                    {status}
                  </Badge>

                  {payment && (
                    <Badge variant={payment.status === "PAID" ? "paid" : "pending"}>
                      {payment.status === "PAID" ? "Bezahlt" : "Zahlung offen"}
                    </Badge>
                  )}
                </div>

                {payment && (
                  <div className="mt-1 text-sm">
                    <p className="font-semibold text-primary">{currency.format(payment.amount)}</p>
                    {payment.appliedDiscountCode && (
                      <p className="text-text-muted text-xs">
                        Rabattcode: {payment.appliedDiscountCode}
                      </p>
                    )}
                  </div>
                )}

                {payment && payment.status === "PAID" && (
                  <Button
                    variant="secondary"
                    className="mt-2 text-xs py-2"
                    disabled={downloadingId === booking.bookingId}
                    onClick={() => handleDownloadInvoice(booking)}
                  >
                    {downloadingId === booking.bookingId ? "Wird geladen..." : "Rechnung herunterladen"}
                  </Button>
                )}

                {!isAdmin && payment && payment.status === "PENDING" && (
                  <Button
                    className="mt-2 text-xs py-2"
                    disabled={confirmingId === payment.id}
                    onClick={() => handlePayNow(payment.id)}
                  >
                    {confirmingId === payment.id ? "Weiterleitung..." : "Jetzt bezahlen"}
                  </Button>
                )}
              </div>
            </Card>
          );
        })}
      </div>

      <ConfirmDialog
        open={pendingDeleteId !== null}
        title="Buchung löschen"
        message="Möchtest du diese Buchung wirklich löschen?"
        confirmLabel="Löschen"
        onConfirm={handleDeleteBooking}
        onCancel={() => setPendingDeleteId(null)}
      />
    </div>
  );
};

export default BookingTable;
