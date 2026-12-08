package steve.bookingssystem.payment.service;

import com.stripe.model.checkout.Session;
import steve.bookingssystem.payment.model.DuplicatePaymentDTO;
import steve.bookingssystem.payment.model.Payment;
import steve.bookingssystem.payment.model.PaymentResponseDTO;

import java.util.List;
import java.util.UUID;

public interface PaymentService {
    PaymentResponseDTO getForBooking(UUID bookingId);

    // Admin-only technical override - see PaymentServiceImpl.confirmPayment.
    PaymentResponseDTO confirmPayment(UUID paymentId);

    // The actual "mark as paid" logic (status, paidAt, invoice generation), shared between the
    // override above and StripeServiceImpl's webhook handler - the real, Stripe-driven path.
    // No authorization check here on purpose: callers (an already-admin-checked confirmPayment,
    // or a signature-verified Stripe webhook) are each responsible for their own gate before
    // calling this.
    Payment markPaid(Payment payment);

    // Admin-only: alle erkannten Doppelzahlungen, neueste zuerst.
    List<DuplicatePaymentDTO> listDuplicates();

    // Admin-only, idempotent: setzt resolvedAt (nur wenn noch leer).
    DuplicatePaymentDTO resolveDuplicate(UUID id);

    // Stripe webhook entry point (called by StripeServiceImpl after signature verification):
    // runs in ONE transaction under a row lock on the payment, so concurrent webhooks and
    // createCheckoutSessionUrl are serialized. PENDING -> paid via markPaid; already PAID with a
    // different session -> recorded as duplicate payment; same session again -> ignored.
    void applyStripePayment(UUID paymentId, Session session, String eventId);
}
