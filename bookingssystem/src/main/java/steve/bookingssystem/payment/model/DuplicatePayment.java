package steve.bookingssystem.payment.model;

import jakarta.persistence.*;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Eine zweite, bezahlte Stripe-Checkout-Session für eine Zahlung, die bereits PAID war.
 * Wird vom Webhook angelegt (einmal pro Session) und vom Admin nach manueller Erstattung
 * im Stripe-Dashboard als erledigt markiert - siehe docs/stripe-payments.md.
 */
@Data
@Entity
@Table(name = "duplicate_payments")
public class DuplicatePayment {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    @ManyToOne(optional = false)
    @JoinColumn(name = "payment_id", nullable = false)
    private Payment payment;

    @Column(nullable = false, unique = true)
    private String stripeSessionId;

    private String stripePaymentIntentId;

    private String stripeEventId;

    // Betrag laut Stripe (amount_total / 100), nicht der gespeicherte Zahlungsbetrag.
    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false)
    private Instant detectedAt;

    private Instant resolvedAt;
}
