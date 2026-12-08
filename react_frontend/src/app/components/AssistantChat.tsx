"use client";

import * as React from "react";
import { useSession } from "next-auth/react";
import Link from "next/link";
import { askAssistant, type AssistantResult } from "../api/assistant.api";
import { createBooking, deleteBooking } from "../api/booking.api";
import { fetchAssistantHistory, logAssistantMessage } from "../api/assistantSession.api";
import { extractErrorMessage } from "../api/apiClient";
import { formatLocalDate } from "../lib/formatDate";
import { Button, TextInput, Alert } from "./ui";
import MarkdownLite from "./MarkdownLite";

const currency = new Intl.NumberFormat("de-DE", { style: "currency", currency: "EUR" });
const timeFormat = new Intl.DateTimeFormat("de-DE", { dateStyle: "short", timeStyle: "short" });

type ActionStatus = "pending" | "processing" | "confirmed" | "declined" | "error";

type ChatMessage =
  | { id: string; role: "user"; kind: "text"; text: string; createdAt?: string }
  | { id: string; role: "assistant"; kind: "text"; text: string; createdAt?: string }
  | {
      id: string;
      role: "assistant";
      kind: "pending_booking";
      roomId: string;
      roomName: string;
      startDate: string;
      endDate: string;
      pricePerDay: number;
      discountCode?: string;
      status: ActionStatus;
      resultText?: string;
      bookingId?: string;
    }
  | {
      id: string;
      role: "assistant";
      kind: "pending_cancellation";
      bookingId: string;
      roomName: string;
      startDate: string;
      endDate: string;
      status: ActionStatus;
      resultText?: string;
    };

const EXAMPLE_QUESTIONS = [
  "Wie viele Buchungen habe ich?",
  "Was ist der günstigste Raum?",
  "Buch mir den günstigsten verfügbaren Raum für morgen bis übermorgen",
];

function resultToMessage(result: AssistantResult): ChatMessage {
  const id = crypto.randomUUID();
  if (result.type === "text") {
    return { id, role: "assistant", kind: "text", text: result.text };
  }
  if (result.type === "pending_booking") {
    return {
      id,
      role: "assistant",
      kind: "pending_booking",
      status: "pending",
      roomId: result.roomId,
      roomName: result.roomName,
      startDate: result.startDate,
      endDate: result.endDate,
      pricePerDay: result.pricePerDay,
      discountCode: result.discountCode,
    };
  }
  return {
    id,
    role: "assistant",
    kind: "pending_cancellation",
    status: "pending",
    bookingId: result.bookingId,
    roomName: result.roomName,
    startDate: result.startDate,
    endDate: result.endDate,
  };
}

// Shared by the full-page /assistant view and the site-wide floating AssistantWidget - only
// the surrounding chrome (page shell vs. floating panel) differs between the two, both give this
// component a parent with a real, bounded height and it fills it (h-full). sessionId is the
// chat session (see assistantSession.api.ts) this instance reads/writes - the parent is
// responsible for mounting a fresh instance (e.g. via `key={sessionId}`) when it changes, so
// this component never has to reset its own state mid-session.
export default function AssistantChat({ sessionId }: { sessionId: string }) {
  const { data: session } = useSession();
  const userId = session?.user?.id ?? null;

  const [messages, setMessages] = React.useState<ChatMessage[]>([]);
  const [historyLoaded, setHistoryLoaded] = React.useState(false);
  const [question, setQuestion] = React.useState("");
  const [sending, setSending] = React.useState(false);
  const [error, setError] = React.useState<string | null>(null);
  const scrollRef = React.useRef<HTMLDivElement>(null);

  // Past conversations are saved server-side (assistant_messages table) so a reload or a
  // revisit doesn't lose them - loaded once as plain read-only text bubbles (a historical
  // pending_booking/pending_cancellation is stored as its already-resolved summary text, not as
  // an interactive proposal again).
  React.useEffect(() => {
    if (!userId) return;
    let cancelled = false;
    fetchAssistantHistory(sessionId)
      .then((entries) => {
        if (cancelled) return;
        setMessages(
          entries.map((e) => ({
            id: e.id,
            role: e.role === "USER" ? "user" : "assistant",
            kind: "text",
            text: e.content,
            createdAt: e.createdAt,
          }))
        );
      })
      .catch((err) => console.error("Verlauf konnte nicht geladen werden:", err))
      .finally(() => setHistoryLoaded(true));
    return () => {
      cancelled = true;
    };
  }, [userId, sessionId]);

  React.useEffect(() => {
    scrollRef.current?.scrollTo({ top: scrollRef.current.scrollHeight, behavior: "smooth" });
  }, [messages]);

  const updateMessage = (id: string, patch: Record<string, unknown>) => {
    setMessages((prev) => prev.map((m) => (m.id === id ? ({ ...m, ...patch } as ChatMessage) : m)));
  };

  const sendQuestion = async (text: string) => {
    const trimmed = text.trim();
    if (!trimmed || sending) return;

    setError(null);
    setMessages((prev) => [...prev, { id: crypto.randomUUID(), role: "user", kind: "text", text: trimmed }]);
    setQuestion("");
    setSending(true);

    try {
      const result = await askAssistant(trimmed, sessionId);
      setMessages((prev) => [...prev, resultToMessage(result)]);
    } catch (err) {
      console.error("Fehler beim Anfragen des KI-Assistenten:", err);
      setError(err instanceof Error ? err.message : "Der KI-Assistent konnte nicht antworten.");
    } finally {
      setSending(false);
    }
  };

  const handleSubmit = (e: React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    sendQuestion(question);
  };

  // Confirmation is a hard gate, not just a prompt suggestion: the OpenAI model only ever proposes
  // roomId/dates via create_booking - the actual mutation happens here, through the same
  // createBooking() call the normal booking form uses, and only after this explicit click.
  const confirmBooking = async (msg: Extract<ChatMessage, { kind: "pending_booking" }>) => {
    if (!userId) return;
    updateMessage(msg.id, { status: "processing" });
    try {
      const booking = await createBooking({
        roomId: msg.roomId,
        userId,
        startTime: msg.startDate,
        endTime: msg.endDate,
        discountCode: msg.discountCode,
      });
      const amount = booking.payment?.amount;
      const resultText =
        amount !== undefined
          ? `Gebucht: ${msg.roomName}, ${formatLocalDate(msg.startDate)} – ${formatLocalDate(msg.endDate)}. Preis: ${currency.format(amount)}`
          : `Gebucht: ${msg.roomName}, ${formatLocalDate(msg.startDate)} – ${formatLocalDate(msg.endDate)}.`;
      updateMessage(msg.id, { status: "confirmed", resultText, bookingId: booking.bookingId });
      logAssistantMessage(sessionId, resultText).catch((err) => console.error("Verlauf konnte nicht gespeichert werden:", err));
    } catch (err) {
      console.error("Fehler beim Anlegen der Buchung:", err);
      updateMessage(msg.id, { status: "error", resultText: extractErrorMessage(err, "Buchung fehlgeschlagen.") });
    }
  };

  const confirmCancellation = async (msg: Extract<ChatMessage, { kind: "pending_cancellation" }>) => {
    updateMessage(msg.id, { status: "processing" });
    try {
      await deleteBooking(msg.bookingId);
      const resultText = `Storniert: ${msg.roomName}, ${formatLocalDate(msg.startDate)} – ${formatLocalDate(msg.endDate)}.`;
      updateMessage(msg.id, { status: "confirmed", resultText });
      logAssistantMessage(sessionId, resultText).catch((err) => console.error("Verlauf konnte nicht gespeichert werden:", err));
    } catch (err) {
      console.error("Fehler beim Stornieren der Buchung:", err);
      updateMessage(msg.id, { status: "error", resultText: extractErrorMessage(err, "Stornierung fehlgeschlagen.") });
    }
  };

  return (
    <div className="flex flex-col h-full min-h-0">
      <div ref={scrollRef} className="flex-1 min-h-0 overflow-y-auto p-4 grid gap-3 content-start">
        {messages.length === 0 && historyLoaded && (
          <div className="grid gap-2">
            <p className="text-sm text-text-muted">Ein paar Beispiele zum Ausprobieren:</p>
            <div className="flex flex-wrap gap-2">
              {EXAMPLE_QUESTIONS.map((q) => (
                <button
                  key={q}
                  type="button"
                  onClick={() => sendQuestion(q)}
                  className="text-xs px-3 py-1.5 rounded-full border border-border-subtle text-text-secondary hover:text-text-primary hover:bg-black/[0.04] transition-colors"
                >
                  {q}
                </button>
              ))}
            </div>
          </div>
        )}

        {messages.map((m) => {
          if (m.kind === "text") {
            return (
              <div key={m.id} className={`max-w-[85%] grid gap-1 ${m.role === "user" ? "self-end justify-items-end" : "self-start justify-items-start"}`}>
                <div
                  className={`px-3.5 py-2.5 rounded-2xl text-sm ${
                    m.role === "user"
                      ? "bg-primary text-white rounded-br-sm"
                      : "bg-black/[0.04] text-text-primary rounded-bl-sm"
                  }`}
                >
                  {m.role === "assistant" ? <MarkdownLite text={m.text} /> : m.text}
                </div>
                {m.createdAt && <span className="text-[11px] text-text-muted px-1">{timeFormat.format(new Date(m.createdAt))}</span>}
              </div>
            );
          }

          const isBooking = m.kind === "pending_booking";
          return (
            <div
              key={m.id}
              className="self-start max-w-[90%] rounded-2xl rounded-bl-sm border border-border-subtle bg-card p-3.5 text-sm grid gap-2.5"
            >
              {isBooking ? (
                <p>
                  <span className="font-semibold">{m.roomName}</span>
                  {", "}
                  {formatLocalDate(m.startDate)} – {formatLocalDate(m.endDate)}
                  {" · "}
                  {currency.format(m.pricePerDay)}/Tag
                  {m.discountCode && <> · Rabattcode: {m.discountCode}</>}
                </p>
              ) : (
                <p>
                  Buchung stornieren: <span className="font-semibold">{m.roomName}</span>
                  {", "}
                  {formatLocalDate(m.startDate)} – {formatLocalDate(m.endDate)}
                </p>
              )}

              {m.status === "pending" && (
                <div className="flex gap-2">
                  <Button
                    variant={isBooking ? "primary" : "danger"}
                    className="text-xs py-1.5 px-3"
                    onClick={() => (isBooking ? confirmBooking(m) : confirmCancellation(m))}
                  >
                    {isBooking ? "Buchen" : "Stornieren"}
                  </Button>
                  <Button
                    variant="secondary"
                    className="text-xs py-1.5 px-3"
                    onClick={() => updateMessage(m.id, { status: "declined" })}
                  >
                    Abbrechen
                  </Button>
                </div>
              )}

              {m.status === "processing" && <p className="text-text-muted">Wird verarbeitet...</p>}
              {m.status === "declined" && <p className="text-text-muted">Abgebrochen.</p>}
              {m.status === "confirmed" && <p className="text-success font-medium">{m.resultText}</p>}
              {m.status === "confirmed" && m.kind === "pending_booking" && m.bookingId && (
                <Link
                  href={`/bookings/${m.bookingId}/payment`}
                  className="justify-self-start text-sm font-semibold text-primary hover:text-primary-hover transition-colors"
                >
                  Jetzt bezahlen
                </Link>
              )}
              {m.status === "error" && <p className="text-danger font-medium">{m.resultText}</p>}
            </div>
          );
        })}

        {sending && (
          <div className="self-start px-3.5 py-2.5 rounded-2xl rounded-bl-sm bg-black/[0.04] text-sm text-text-muted">
            Denkt nach...
          </div>
        )}
      </div>

      {error && (
        <div className="px-4 pt-2">
          <Alert variant="danger">{error}</Alert>
        </div>
      )}

      <form onSubmit={handleSubmit} className="flex items-end gap-2 p-4 border-t border-border-subtle">
        <div className="flex-1">
          <TextInput
            label="Deine Frage"
            placeholder="z. B. wie viele Buchungen du hast..."
            value={question}
            onChange={(e) => setQuestion(e.target.value)}
            disabled={sending}
          />
        </div>
        <Button type="submit" disabled={sending || !question.trim()}>
          {sending ? "..." : "Senden"}
        </Button>
      </form>
    </div>
  );
}
