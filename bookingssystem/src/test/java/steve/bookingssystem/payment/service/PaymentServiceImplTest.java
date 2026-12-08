package steve.bookingssystem.payment.service;

import com.stripe.model.checkout.Session;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import steve.bookingssystem.booking.model.Booking;
import steve.bookingssystem.invoice.service.InvoiceService;
import steve.bookingssystem.exception.ResourceNotFoundException;
import steve.bookingssystem.payment.model.DuplicatePayment;
import steve.bookingssystem.payment.model.DuplicatePaymentDTO;
import steve.bookingssystem.payment.model.Payment;
import steve.bookingssystem.payment.model.PaymentStatus;
import steve.bookingssystem.payment.repository.DuplicatePaymentRepository;
import steve.bookingssystem.payment.repository.PaymentRepository;
import steve.bookingssystem.security.AuthorizationService;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentServiceImplTest {

    private static final UUID PAYMENT_ID = UUID.randomUUID();
    private static final UUID BOOKING_ID = UUID.randomUUID();

    @Mock
    private PaymentRepository paymentRepository;
    @Mock
    private DuplicatePaymentRepository duplicatePaymentRepository;
    @Mock
    private AuthorizationService authorizationService;
    @Mock
    private InvoiceService invoiceService;

    @InjectMocks
    private PaymentServiceImpl paymentService;

    private Payment pendingPayment() {
        Booking booking = new Booking();
        booking.setBookingId(BOOKING_ID);

        Payment payment = new Payment();
        payment.setId(PAYMENT_ID);
        payment.setBooking(booking);
        payment.setAmount(new BigDecimal("150.00"));
        payment.setStatus(PaymentStatus.PENDING);
        return payment;
    }

    @Test
    void confirmPayment_marksPaidAndGeneratesInvoice() {
        Payment payment = pendingPayment();
        when(paymentRepository.findById(PAYMENT_ID)).thenReturn(Optional.of(payment));

        paymentService.confirmPayment(PAYMENT_ID);

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(payment.getPaidAt()).isNotNull();
        verify(paymentRepository).save(payment);
        verify(invoiceService).generateForPayment(payment);
    }

    @Test
    void confirmPayment_throwsWhenAlreadyPaid() {
        Payment payment = pendingPayment();
        payment.setStatus(PaymentStatus.PAID);
        when(paymentRepository.findById(PAYMENT_ID)).thenReturn(Optional.of(payment));

        assertThatThrownBy(() -> paymentService.confirmPayment(PAYMENT_ID))
                .isInstanceOf(IllegalStateException.class);

        verify(invoiceService, never()).generateForPayment(any());
    }

    @Test
    void confirmPayment_requiresAdmin() {
        doThrow(new AccessDeniedException("Admin only")).when(authorizationService).requireAdmin();

        assertThatThrownBy(() -> paymentService.confirmPayment(PAYMENT_ID))
                .isInstanceOf(AccessDeniedException.class);

        verify(paymentRepository, never()).findById(any());
    }

    private DuplicatePayment duplicate(Instant detectedAt, Instant resolvedAt) {
        DuplicatePayment d = new DuplicatePayment();
        d.setId(UUID.randomUUID());
        d.setPayment(pendingPayment());
        d.setStripeSessionId("cs_" + d.getId());
        d.setAmount(new BigDecimal("150.00"));
        d.setDetectedAt(detectedAt);
        d.setResolvedAt(resolvedAt);
        return d;
    }

    @Test
    void listDuplicates_admin_returnsDtosFromRepositoryOrder() {
        DuplicatePayment newer = duplicate(Instant.now(), null);
        DuplicatePayment older = duplicate(Instant.now().minusSeconds(60), null);
        when(duplicatePaymentRepository.findAllByOrderByDetectedAtDesc()).thenReturn(List.of(newer, older));

        List<DuplicatePaymentDTO> result = paymentService.listDuplicates();

        assertThat(result).extracting(DuplicatePaymentDTO::getId).containsExactly(newer.getId(), older.getId());
        assertThat(result.get(0).getPaymentId()).isEqualTo(PAYMENT_ID);
        assertThat(result.get(0).getBookingId()).isEqualTo(BOOKING_ID);
    }

    @Test
    void listDuplicates_nonAdmin_isForbidden() {
        doThrow(new AccessDeniedException("Admin only")).when(authorizationService).requireAdmin();

        assertThatThrownBy(() -> paymentService.listDuplicates()).isInstanceOf(AccessDeniedException.class);

        verify(duplicatePaymentRepository, never()).findAllByOrderByDetectedAtDesc();
    }

    @Test
    void resolveDuplicate_setsResolvedAt() {
        DuplicatePayment d = duplicate(Instant.now(), null);
        when(duplicatePaymentRepository.findById(d.getId())).thenReturn(Optional.of(d));

        DuplicatePaymentDTO dto = paymentService.resolveDuplicate(d.getId());

        assertThat(dto.getResolvedAt()).isNotNull();
        verify(duplicatePaymentRepository).save(d);
    }

    @Test
    void resolveDuplicate_alreadyResolved_isIdempotent() {
        Instant resolvedAt = Instant.now().minusSeconds(3600);
        DuplicatePayment d = duplicate(Instant.now().minusSeconds(7200), resolvedAt);
        when(duplicatePaymentRepository.findById(d.getId())).thenReturn(Optional.of(d));

        DuplicatePaymentDTO dto = paymentService.resolveDuplicate(d.getId());

        assertThat(dto.getResolvedAt()).isEqualTo(resolvedAt);
        verify(duplicatePaymentRepository, never()).save(any());
    }

    @Test
    void resolveDuplicate_unknownId_throwsNotFound() {
        UUID id = UUID.randomUUID();
        when(duplicatePaymentRepository.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> paymentService.resolveDuplicate(id)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void resolveDuplicate_nonAdmin_isForbidden() {
        doThrow(new AccessDeniedException("Admin only")).when(authorizationService).requireAdmin();

        assertThatThrownBy(() -> paymentService.resolveDuplicate(UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);

        verify(duplicatePaymentRepository, never()).findById(any());
    }

    // ---- applyStripePayment (webhook) ----

    private Session stripeSession(String id) {
        Session s = new Session();
        s.setId(id);
        s.setAmountTotal(15000L);
        s.setPaymentIntent("pi_1");
        return s;
    }

    @Test
    void applyStripePayment_pending_storesSessionAndMarksPaid() {
        Payment payment = pendingPayment();
        payment.setStripeCheckoutSessionId("cs_other");
        when(paymentRepository.findByIdForUpdate(PAYMENT_ID)).thenReturn(Optional.of(payment));

        paymentService.applyStripePayment(PAYMENT_ID, stripeSession("cs_paid"), "evt_1");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(payment.getStripeCheckoutSessionId()).isEqualTo("cs_paid");
        assertThat(payment.getPaidStripeSessionId()).isEqualTo("cs_paid");
        verify(invoiceService).generateForPayment(payment);
        verify(duplicatePaymentRepository, never()).save(any());
    }

    @Test
    void applyStripePayment_unknownPayment_isIgnored() {
        when(paymentRepository.findByIdForUpdate(PAYMENT_ID)).thenReturn(Optional.empty());

        paymentService.applyStripePayment(PAYMENT_ID, stripeSession("cs_x"), "evt_1");

        verify(invoiceService, never()).generateForPayment(any());
    }

    @Test
    void applyStripePayment_paidSameSession_isIgnored() {
        Payment payment = pendingPayment();
        payment.setStatus(PaymentStatus.PAID);
        payment.setPaidStripeSessionId("cs_paid");
        when(paymentRepository.findByIdForUpdate(PAYMENT_ID)).thenReturn(Optional.of(payment));

        paymentService.applyStripePayment(PAYMENT_ID, stripeSession("cs_paid"), "evt_1");

        verify(duplicatePaymentRepository, never()).save(any());
        verify(invoiceService, never()).generateForPayment(any());
    }

    @Test
    void applyStripePayment_paidOtherSession_recordsDuplicateAndKeepsPayment() {
        Payment payment = pendingPayment();
        payment.setStatus(PaymentStatus.PAID);
        payment.setPaidStripeSessionId("cs_first");
        payment.setStripeCheckoutSessionId("cs_first");
        when(paymentRepository.findByIdForUpdate(PAYMENT_ID)).thenReturn(Optional.of(payment));
        when(duplicatePaymentRepository.existsByStripeSessionId("cs_second")).thenReturn(false);

        paymentService.applyStripePayment(PAYMENT_ID, stripeSession("cs_second"), "evt_2");

        ArgumentCaptor<DuplicatePayment> captor = ArgumentCaptor.forClass(DuplicatePayment.class);
        verify(duplicatePaymentRepository).save(captor.capture());
        DuplicatePayment saved = captor.getValue();
        assertThat(saved.getPayment()).isSameAs(payment);
        assertThat(saved.getStripeSessionId()).isEqualTo("cs_second");
        assertThat(saved.getStripePaymentIntentId()).isEqualTo("pi_1");
        assertThat(saved.getStripeEventId()).isEqualTo("evt_2");
        assertThat(saved.getAmount()).isEqualByComparingTo("150.00");
        assertThat(saved.getDetectedAt()).isNotNull();
        assertThat(saved.getResolvedAt()).isNull();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(payment.getPaidStripeSessionId()).isEqualTo("cs_first");
        verify(invoiceService, never()).generateForPayment(any());
    }

    @Test
    void applyStripePayment_manuallyConfirmedThenStripePays_isDuplicate() {
        Payment payment = pendingPayment();
        payment.setStatus(PaymentStatus.PAID); // admin override: paidStripeSessionId stays null
        payment.setStripeCheckoutSessionId("cs_open");
        when(paymentRepository.findByIdForUpdate(PAYMENT_ID)).thenReturn(Optional.of(payment));

        paymentService.applyStripePayment(PAYMENT_ID, stripeSession("cs_open"), "evt_3");

        verify(duplicatePaymentRepository).save(any(DuplicatePayment.class));
    }

    @Test
    void applyStripePayment_redeliveryOfDuplicateSession_savesNoSecondEntry() {
        Payment payment = pendingPayment();
        payment.setStatus(PaymentStatus.PAID);
        payment.setPaidStripeSessionId("cs_first");
        when(paymentRepository.findByIdForUpdate(PAYMENT_ID)).thenReturn(Optional.of(payment));
        when(duplicatePaymentRepository.existsByStripeSessionId("cs_second")).thenReturn(true);

        paymentService.applyStripePayment(PAYMENT_ID, stripeSession("cs_second"), "evt_2");

        verify(duplicatePaymentRepository, never()).save(any());
    }
}
