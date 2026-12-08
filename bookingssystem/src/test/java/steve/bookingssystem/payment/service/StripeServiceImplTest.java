package steve.bookingssystem.payment.service;

import com.stripe.Stripe;
import com.stripe.exception.ApiConnectionException;
import com.stripe.model.checkout.Session;
import com.stripe.net.Webhook;
import com.stripe.param.checkout.SessionCreateParams;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import steve.bookingssystem.booking.model.Booking;
import steve.bookingssystem.payment.model.Payment;
import steve.bookingssystem.payment.model.PaymentStatus;
import steve.bookingssystem.payment.repository.PaymentRepository;
import steve.bookingssystem.room.model.Room;
import steve.bookingssystem.security.AuthorizationService;
import steve.bookingssystem.user.model.User;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StripeServiceImplTest {

    private static final UUID BOOKING_ID = UUID.randomUUID();
    private static final UUID PAYMENT_ID = UUID.randomUUID();
    private static final String WEBHOOK_SECRET = "whsec_test";

    @Mock
    private PaymentRepository paymentRepository;
    @Mock
    private AuthorizationService authorizationService;
    @Mock
    private PaymentService paymentService;
    @Mock
    private StripeGateway stripeGateway;

    @InjectMocks
    private StripeServiceImpl service;

    @BeforeEach
    void configure() {
        ReflectionTestUtils.setField(service, "secretKey", "sk_test_dummy");
        ReflectionTestUtils.setField(service, "webhookSecret", WEBHOOK_SECRET);
        ReflectionTestUtils.setField(service, "frontendUrl", "http://localhost:3000");
    }

    private StripeServiceImpl serviceWithFrontendUrl(String url) {
        StripeServiceImpl s = new StripeServiceImpl();
        ReflectionTestUtils.setField(s, "frontendUrl", url);
        return s;
    }

    private Payment payment(PaymentStatus status, String sessionId) {
        User user = new User();
        user.setId(UUID.randomUUID());
        Room room = new Room();
        room.setName("Raum A");
        Booking booking = new Booking();
        booking.setBookingId(BOOKING_ID);
        booking.setUser(user);
        booking.setRoom(room);
        booking.setStartTime(LocalDate.of(2026, 3, 1));
        booking.setEndTime(LocalDate.of(2026, 3, 3));

        Payment payment = new Payment();
        payment.setId(PAYMENT_ID);
        payment.setBooking(booking);
        payment.setAmount(new BigDecimal("150.00"));
        payment.setStatus(status);
        payment.setStripeCheckoutSessionId(sessionId);
        return payment;
    }

    private Session session(String id, String status, String url) {
        Session s = new Session();
        s.setId(id);
        s.setStatus(status);
        s.setUrl(url);
        return s;
    }

    // ---- return URLs ----

    @Test
    void buildReturnUrl_success_pointsToPaymentPageOfBooking() {
        assertThat(serviceWithFrontendUrl("http://localhost:3000").buildReturnUrl(BOOKING_ID, "success"))
                .isEqualTo("http://localhost:3000/bookings/" + BOOKING_ID + "/payment?payment=success");
    }

    @Test
    void buildReturnUrl_cancelled_pointsToPaymentPageOfBooking() {
        assertThat(serviceWithFrontendUrl("http://localhost:3000").buildReturnUrl(BOOKING_ID, "cancelled"))
                .isEqualTo("http://localhost:3000/bookings/" + BOOKING_ID + "/payment?payment=cancelled");
    }

    @Test
    void buildReturnUrl_trailingSlashInFrontendUrl_noDoubleSlash() {
        assertThat(serviceWithFrontendUrl("https://example.com/").buildReturnUrl(BOOKING_ID, "success"))
                .isEqualTo("https://example.com/bookings/" + BOOKING_ID + "/payment?payment=success");
    }

    // ---- createCheckoutSessionUrl ----

    @Test
    void createCheckoutSessionUrl_notConfigured_throws() {
        ReflectionTestUtils.setField(service, "secretKey", "");

        assertThatThrownBy(() -> service.createCheckoutSessionUrl(PAYMENT_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Stripe ist auf diesem Server nicht konfiguriert");
    }

    @Test
    void createCheckoutSessionUrl_noStoredSession_createsNewAndStoresId() throws Exception {
        Payment payment = payment(PaymentStatus.PENDING, null);
        when(paymentRepository.findByIdForUpdate(PAYMENT_ID)).thenReturn(Optional.of(payment));
        when(stripeGateway.createSession(any())).thenReturn(session("cs_new", "open", "https://stripe/new"));

        String url = service.createCheckoutSessionUrl(PAYMENT_ID);

        assertThat(url).isEqualTo("https://stripe/new");
        assertThat(payment.getStripeCheckoutSessionId()).isEqualTo("cs_new");
        verify(paymentRepository).save(payment);
        verify(stripeGateway, never()).retrieveSession(anyString());
    }

    @Test
    void createCheckoutSessionUrl_newSession_expiresInAbout30Minutes() throws Exception {
        Payment payment = payment(PaymentStatus.PENDING, null);
        when(paymentRepository.findByIdForUpdate(PAYMENT_ID)).thenReturn(Optional.of(payment));
        when(stripeGateway.createSession(any())).thenReturn(session("cs_new", "open", "https://stripe/new"));

        long before = Instant.now().getEpochSecond();
        service.createCheckoutSessionUrl(PAYMENT_ID);
        long after = Instant.now().getEpochSecond();

        ArgumentCaptor<SessionCreateParams> captor = ArgumentCaptor.forClass(SessionCreateParams.class);
        verify(stripeGateway).createSession(captor.capture());
        long expiresAt = captor.getValue().getExpiresAt();
        long thirtyMin = StripeServiceImpl.SESSION_VALIDITY.getSeconds();
        // 30 min plus the 1 min safety margin for Stripe's "at least 30 minutes" rule
        assertThat(expiresAt).isBetween(before + thirtyMin, after + thirtyMin + 61);
    }

    @Test
    void createCheckoutSessionUrl_storedSessionOpen_reusesUrlWithoutNewSession() throws Exception {
        Payment payment = payment(PaymentStatus.PENDING, "cs_old");
        when(paymentRepository.findByIdForUpdate(PAYMENT_ID)).thenReturn(Optional.of(payment));
        when(stripeGateway.retrieveSession("cs_old")).thenReturn(session("cs_old", "open", "https://stripe/old"));

        String url = service.createCheckoutSessionUrl(PAYMENT_ID);

        assertThat(url).isEqualTo("https://stripe/old");
        verify(stripeGateway, never()).createSession(any());
        assertThat(payment.getStripeCheckoutSessionId()).isEqualTo("cs_old");
    }

    @Test
    void createCheckoutSessionUrl_storedSessionExpired_createsNewAndStoresNewId() throws Exception {
        Payment payment = payment(PaymentStatus.PENDING, "cs_old");
        when(paymentRepository.findByIdForUpdate(PAYMENT_ID)).thenReturn(Optional.of(payment));
        when(stripeGateway.retrieveSession("cs_old")).thenReturn(session("cs_old", "expired", null));
        when(stripeGateway.createSession(any())).thenReturn(session("cs_new", "open", "https://stripe/new"));

        String url = service.createCheckoutSessionUrl(PAYMENT_ID);

        assertThat(url).isEqualTo("https://stripe/new");
        assertThat(payment.getStripeCheckoutSessionId()).isEqualTo("cs_new");
    }

    @Test
    void createCheckoutSessionUrl_storedSessionComplete_throwsConflictWithoutNewSession() throws Exception {
        Payment payment = payment(PaymentStatus.PENDING, "cs_old");
        when(paymentRepository.findByIdForUpdate(PAYMENT_ID)).thenReturn(Optional.of(payment));
        when(stripeGateway.retrieveSession("cs_old")).thenReturn(session("cs_old", "complete", null));

        assertThatThrownBy(() -> service.createCheckoutSessionUrl(PAYMENT_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Zahlung wird gerade bestätigt");

        verify(stripeGateway, never()).createSession(any());
    }

    @Test
    void createCheckoutSessionUrl_retrieveFails_createsNewSession() throws Exception {
        Payment payment = payment(PaymentStatus.PENDING, "cs_old");
        when(paymentRepository.findByIdForUpdate(PAYMENT_ID)).thenReturn(Optional.of(payment));
        when(stripeGateway.retrieveSession("cs_old")).thenThrow(new ApiConnectionException("down"));
        when(stripeGateway.createSession(any())).thenReturn(session("cs_new", "open", "https://stripe/new"));

        assertThat(service.createCheckoutSessionUrl(PAYMENT_ID)).isEqualTo("https://stripe/new");
        assertThat(payment.getStripeCheckoutSessionId()).isEqualTo("cs_new");
    }

    @Test
    void createCheckoutSessionUrl_alreadyPaid_throwsConflict() throws Exception {
        when(paymentRepository.findByIdForUpdate(PAYMENT_ID))
                .thenReturn(Optional.of(payment(PaymentStatus.PAID, "cs_old")));

        assertThatThrownBy(() -> service.createCheckoutSessionUrl(PAYMENT_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Payment is already marked as paid");

        verify(stripeGateway, never()).createSession(any());
    }

    // ---- handleWebhookEvent ----

    private String signatureFor(String payload) throws Exception {
        long ts = Instant.now().getEpochSecond();
        String sig = Webhook.Util.computeHmacSha256(WEBHOOK_SECRET, ts + "." + payload);
        return "t=" + ts + ",v1=" + sig;
    }

    private void deliver(String eventId, String sessionId) throws Exception {
        String payload = "{\"id\":\"" + eventId + "\",\"object\":\"event\",\"api_version\":\"" + Stripe.API_VERSION
                + "\",\"type\":\"checkout.session.completed\",\"data\":{\"object\":{\"id\":\"" + sessionId
                + "\",\"object\":\"checkout.session\",\"client_reference_id\":\"" + PAYMENT_ID
                + "\",\"amount_total\":15000,\"payment_intent\":\"pi_1\"}}}";
        service.handleWebhookEvent(payload, signatureFor(payload));
    }

    @Test
    void webhook_completedEvent_delegatesToTransactionalPaymentService() throws Exception {
        deliver("evt_1", "cs_paid");

        ArgumentCaptor<Session> captor = ArgumentCaptor.forClass(Session.class);
        verify(paymentService).applyStripePayment(org.mockito.ArgumentMatchers.eq(PAYMENT_ID), captor.capture(),
                org.mockito.ArgumentMatchers.eq("evt_1"));
        assertThat(captor.getValue().getId()).isEqualTo("cs_paid");
    }

    @Test
    void webhook_invalidSignature_throwsAndDoesNotDelegate() {
        assertThatThrownBy(() -> service.handleWebhookEvent("{}", "t=1,v1=bad"))
                .isInstanceOf(IllegalArgumentException.class);

        verify(paymentService, never()).applyStripePayment(any(), any(), any());
    }
}
