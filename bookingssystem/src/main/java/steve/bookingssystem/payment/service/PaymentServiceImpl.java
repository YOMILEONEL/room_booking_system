package steve.bookingssystem.payment.service;

import com.stripe.model.checkout.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import steve.bookingssystem.exception.ResourceNotFoundException;
import steve.bookingssystem.invoice.service.InvoiceService;
import steve.bookingssystem.payment.model.DuplicatePayment;
import steve.bookingssystem.payment.model.DuplicatePaymentDTO;
import steve.bookingssystem.payment.model.Payment;
import steve.bookingssystem.payment.model.PaymentResponseDTO;
import steve.bookingssystem.payment.model.PaymentStatus;
import steve.bookingssystem.payment.repository.DuplicatePaymentRepository;
import steve.bookingssystem.payment.repository.PaymentRepository;
import steve.bookingssystem.security.AuthorizationService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@Service
public class PaymentServiceImpl implements PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentServiceImpl.class);

    @Autowired
    private PaymentRepository paymentRepository;
    @Autowired
    private DuplicatePaymentRepository duplicatePaymentRepository;
    @Autowired
    private AuthorizationService authorizationService;
    @Autowired
    private InvoiceService invoiceService;

    @Override
    public PaymentResponseDTO getForBooking(UUID bookingId) {
        Payment payment = paymentRepository.findByBooking_BookingId(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found for booking: " + bookingId));
        authorizationService.requireOwnerOrAdmin(payment.getBooking().getUser().getId());
        return PaymentResponseDTO.from(payment);
    }

    // Technical override, not part of the normal flow anymore - payments are meant to reach PAID
    // only via Stripe (see StripeServiceImpl.handleWebhookEvent, which calls the same markPaid()
    // below). Kept for edge cases the payment provider can't cover on its own (e.g. cash paid in
    // person) and deliberately not exposed in the admin UI anymore - see docs/stripe-payments.md.
    @Override
    @Transactional
    public PaymentResponseDTO confirmPayment(UUID paymentId) {
        authorizationService.requireAdmin();
        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found: " + paymentId));
        return PaymentResponseDTO.from(markPaid(payment));
    }

    // Shared by confirmPayment (admin override) and StripeServiceImpl (the real, Stripe-driven
    // path). @Transactional so a failure while generating the invoice (e.g. an invoice-number
    // collision, see InvoiceServiceImpl) rolls the PAID status back too, instead of leaving a
    // payment marked PAID that never gets an invoice.
    @Override
    @Transactional
    public Payment markPaid(Payment payment) {
        if (payment.getStatus() == PaymentStatus.PAID) {
            throw new IllegalStateException("Payment is already marked as paid");
        }

        payment.setStatus(PaymentStatus.PAID);
        payment.setPaidAt(Instant.now());
        paymentRepository.save(payment);
        invoiceService.generateForPayment(payment);
        return payment;
    }

    @Override
    @Transactional(readOnly = true)
    public List<DuplicatePaymentDTO> listDuplicates() {
        authorizationService.requireAdmin();
        return duplicatePaymentRepository.findAllByOrderByDetectedAtDesc().stream()
                .map(DuplicatePaymentDTO::from)
                .toList();
    }

    @Override
    @Transactional
    public DuplicatePaymentDTO resolveDuplicate(UUID id) {
        authorizationService.requireAdmin();
        DuplicatePayment duplicate = duplicatePaymentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Duplicate payment not found: " + id));
        if (duplicate.getResolvedAt() == null) {
            duplicate.setResolvedAt(nowMicros());
            duplicatePaymentRepository.save(duplicate);
        }
        return DuplicatePaymentDTO.from(duplicate);
    }

    // Micros like the DB column, so a response right after saving matches what later reads return.
    static Instant nowMicros() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    @Override
    @Transactional
    public void applyStripePayment(UUID paymentId, Session session, String eventId) {
        // Row lock: a parallel webhook for the same payment waits here and then sees PAID.
        Payment payment = paymentRepository.findByIdForUpdate(paymentId).orElse(null);
        if (payment == null) {
            log.warn("[stripe] checkout.session.completed event {} references unknown payment {}", eventId, paymentId);
            return;
        }

        if (payment.getStatus() == PaymentStatus.PAID) {
            // Stripe delivers webhooks at-least-once - a repeated delivery for the session that
            // confirmed this payment is expected, so DEBUG. A null paidStripeSessionId (manually
            // confirmed) never matches, so a later Stripe payment counts as a duplicate.
            if (session.getId() != null && session.getId().equals(payment.getPaidStripeSessionId())) {
                log.debug("[stripe] payment {} already PAID, ignoring duplicate webhook delivery (event {})", paymentId, eventId);
                return;
            }
            recordDuplicatePayment(payment, session, eventId);
            return;
        }

        // Remember which session was actually paid (may differ from the last one created).
        payment.setStripeCheckoutSessionId(session.getId());
        payment.setPaidStripeSessionId(session.getId());
        markPaid(payment);
        log.info("[stripe] payment {} marked PAID via webhook (event {})", paymentId, eventId);
    }

    // Nothing is changed on the payment; the case is logged and stored once per session for the
    // admin to refund manually. Under the payment row lock the exists-check is race-free.
    private void recordDuplicatePayment(Payment payment, Session session, String eventId) {
        BigDecimal amount = session.getAmountTotal() != null
                ? BigDecimal.valueOf(session.getAmountTotal()).divide(BigDecimal.valueOf(100), 2, RoundingMode.UNNECESSARY)
                : payment.getAmount();
        log.warn("[stripe] DUPLICATE PAYMENT: payment {} already PAID, but session {} (event {}) was paid too, amount {} EUR - manual refund needed",
                payment.getId(), session.getId(), eventId, amount);

        if (duplicatePaymentRepository.existsByStripeSessionId(session.getId())) {
            return;
        }
        DuplicatePayment duplicate = new DuplicatePayment();
        duplicate.setPayment(payment);
        duplicate.setStripeSessionId(session.getId());
        duplicate.setStripePaymentIntentId(session.getPaymentIntent());
        duplicate.setStripeEventId(eventId);
        duplicate.setAmount(amount);
        duplicate.setDetectedAt(nowMicros());
        duplicatePaymentRepository.save(duplicate);
    }
}
