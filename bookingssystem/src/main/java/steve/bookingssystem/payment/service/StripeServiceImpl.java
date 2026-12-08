package steve.bookingssystem.payment.service;

import com.stripe.exception.SignatureVerificationException;
import com.stripe.exception.StripeException;
import com.stripe.model.Event;
import com.stripe.model.EventDataObjectDeserializer;
import com.stripe.model.checkout.Session;
import com.stripe.net.Webhook;
import com.stripe.param.checkout.SessionCreateParams;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import steve.bookingssystem.exception.ResourceNotFoundException;
import steve.bookingssystem.payment.model.Payment;
import steve.bookingssystem.payment.model.PaymentStatus;
import steve.bookingssystem.payment.repository.PaymentRepository;
import steve.bookingssystem.security.AuthorizationService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

@Service
public class StripeServiceImpl implements StripeService {

    private static final Logger log = LoggerFactory.getLogger(StripeServiceImpl.class);
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    /** How long a created Checkout Session stays payable. */
    static final Duration SESSION_VALIDITY = Duration.ofMinutes(30);
    // Stripe rejects expires_at less than 30 minutes ahead of *its* clock. Without this small
    // margin, request latency/clock skew would turn an exact 30 minutes into an API error.
    private static final Duration STRIPE_EXPIRY_MARGIN = Duration.ofMinutes(1);

    @Autowired
    private PaymentRepository paymentRepository;
    @Autowired
    private StripeGateway stripeGateway;
    @Autowired
    private AuthorizationService authorizationService;
    // Reused rather than duplicated: PaymentServiceImpl.markPaid already does status/paidAt/
    // invoice generation atomically (@Transactional) - see PaymentServiceImpl.confirmPayment for
    // the (now admin-only-override) other caller of the same method.
    @Autowired
    private PaymentService paymentService;

    @Value("${stripe.secret-key}")
    private String secretKey;
    @Value("${stripe.webhook-secret}")
    private String webhookSecret;
    @Value("${app.frontend-url}")
    private String frontendUrl;

    /** Rücksprung-URL zur Zahlungsseite der Buchung (ohne doppelten Slash). */
    String buildReturnUrl(UUID bookingId, String outcome) {
        String base = frontendUrl.endsWith("/") ? frontendUrl.substring(0, frontendUrl.length() - 1) : frontendUrl;
        return base + "/bookings/" + bookingId + "/payment?payment=" + outcome;
    }

    // @Transactional + row lock: the payment row stays locked until commit, so a parallel call
    // for the same payment waits here and then finds the session id stored by the first one
    // (reuse) instead of creating a second Checkout Session.
    @Override
    @Transactional
    public String createCheckoutSessionUrl(UUID paymentId) {
        if (secretKey == null || secretKey.isBlank()) {
            throw new IllegalStateException("Stripe ist auf diesem Server nicht konfiguriert");
        }

        Payment payment = paymentRepository.findByIdForUpdate(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found: " + paymentId));
        authorizationService.requireOwnerOrAdmin(payment.getBooking().getUser().getId());

        if (payment.getStatus() == PaymentStatus.PAID) {
            throw new IllegalStateException("Payment is already marked as paid");
        }

        String existingSessionId = payment.getStripeCheckoutSessionId();
        if (existingSessionId != null && !existingSessionId.isBlank()) {
            try {
                Session existing = stripeGateway.retrieveSession(existingSessionId);
                String status = existing.getStatus();
                if ("open".equals(status) && existing.getUrl() != null) {
                    return existing.getUrl();
                }
                if ("complete".equals(status)) {
                    // Paid at Stripe, webhook not processed yet - a new session would allow a second payment.
                    throw new IllegalStateException("Zahlung wird gerade bestätigt");
                }
                // "expired" (or anything else unusable): fall through to a new session.
            } catch (StripeException e) {
                log.warn("[stripe] session {} of payment {} could not be retrieved, creating a new one: {}",
                        existingSessionId, paymentId, e.getMessage());
            }
        }

        // amount is already stored with scale 2 (DB column precision=10, scale=2) - setScale
        // here is just defensive, then shift two places for Stripe's "smallest currency unit"
        // (cents) convention. longValueExact() is safe: the fractional part is always zero after
        // this multiplication for a 2-decimal amount.
        long amountInCents = payment.getAmount()
                .setScale(2, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100))
                .longValueExact();

        String roomName = payment.getBooking().getRoom().getName();
        String period = DATE_FORMAT.format(payment.getBooking().getStartTime())
                + " – " + DATE_FORMAT.format(payment.getBooking().getEndTime());

        try {
            SessionCreateParams params = SessionCreateParams.builder()
                    .setMode(SessionCreateParams.Mode.PAYMENT)
                    .setSuccessUrl(buildReturnUrl(payment.getBooking().getBookingId(), "success"))
                    .setCancelUrl(buildReturnUrl(payment.getBooking().getBookingId(), "cancelled"))
                    .setExpiresAt(Instant.now().plus(SESSION_VALIDITY).plus(STRIPE_EXPIRY_MARGIN).getEpochSecond())
                    // Read back in the webhook (handleWebhookEvent below) to find the matching
                    // Payment row - the only correlation the webhook actually relies on.
                    .setClientReferenceId(payment.getId().toString())
                    .addLineItem(SessionCreateParams.LineItem.builder()
                            .setQuantity(1L)
                            .setPriceData(SessionCreateParams.LineItem.PriceData.builder()
                                    .setCurrency("eur")
                                    .setUnitAmount(amountInCents)
                                    .setProductData(SessionCreateParams.LineItem.PriceData.ProductData.builder()
                                            .setName(roomName + ", " + period)
                                            .build())
                                    .build())
                            .build())
                    .build();

            Session session = stripeGateway.createSession(params);

            // Read on the next call to reuse this session while it is still open.
            payment.setStripeCheckoutSessionId(session.getId());
            paymentRepository.save(payment);

            return session.getUrl();
        } catch (StripeException e) {
            throw new IllegalStateException("Stripe-Checkout konnte nicht gestartet werden", e);
        }
    }

    @Override
    public void handleWebhookEvent(String payload, String signatureHeader) {
        if (webhookSecret == null || webhookSecret.isBlank()) {
            throw new IllegalStateException("Stripe-Webhook ist auf diesem Server nicht konfiguriert");
        }

        Event event;
        try {
            event = Webhook.constructEvent(payload, signatureHeader, webhookSecret);
        } catch (SignatureVerificationException e) {
            // The one thing standing between "public, unauthenticated endpoint" and "anyone can
            // mark any booking as paid for free" - see docs/stripe-payments.md.
            // Logged here because GlobalExceptionHandler turns this into a plain 400 without
            // logging: otherwise a wrong STRIPE_WEBHOOK_SECRET only shows up in Stripe's own
            // delivery log, not in Loki/Grafana. Neither the secret nor the header is logged.
            log.warn("[stripe] webhook rejected: invalid signature - check STRIPE_WEBHOOK_SECRET");
            throw new IllegalArgumentException("Invalid Stripe webhook signature", e);
        }

        // Card payments (the only method this integration offers, see docs/stripe-payments.md)
        // complete synchronously, so this one event type covers the whole flow. Every other
        // event Stripe might send is deliberately ignored, not an error.
        if (!"checkout.session.completed".equals(event.getType())) {
            return;
        }

        EventDataObjectDeserializer deserializer = event.getDataObjectDeserializer();
        if (deserializer.getObject().isEmpty()) {
            return;
        }
        if (!(deserializer.getObject().get() instanceof Session session)) {
            return;
        }

        String clientReferenceId = session.getClientReferenceId();
        if (clientReferenceId == null) {
            log.warn("[stripe] checkout.session.completed event {} has no client_reference_id, ignoring", event.getId());
            return;
        }

        UUID paymentId;
        try {
            paymentId = UUID.fromString(clientReferenceId);
        } catch (IllegalArgumentException e) {
            log.warn("[stripe] checkout.session.completed event {} has a non-UUID client_reference_id '{}', ignoring",
                    event.getId(), clientReferenceId);
            return;
        }

        // Loading, locking and state change happen in one transaction inside PaymentService.
        paymentService.applyStripePayment(paymentId, session, event.getId());
    }
}
