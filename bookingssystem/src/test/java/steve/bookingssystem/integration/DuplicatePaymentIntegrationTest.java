package steve.bookingssystem.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stripe.model.checkout.Session;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import steve.bookingssystem.payment.model.DuplicatePayment;
import steve.bookingssystem.payment.model.Payment;
import steve.bookingssystem.payment.model.PaymentStatus;
import steve.bookingssystem.payment.repository.DuplicatePaymentRepository;
import steve.bookingssystem.payment.repository.PaymentRepository;
import steve.bookingssystem.payment.service.PaymentService;
import steve.bookingssystem.payment.service.StripeGateway;
import steve.bookingssystem.user.model.User;
import steve.bookingssystem.user.model.UserRole;
import steve.bookingssystem.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "stripe.secret-key=sk_test_dummy")
class DuplicatePaymentIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private PaymentRepository paymentRepository;
    @Autowired
    private DuplicatePaymentRepository duplicatePaymentRepository;

    @Autowired
    private PaymentService paymentService;

    @MockitoBean
    private StripeGateway stripeGateway;

    private JsonNode register(String email) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "email", email, "password", "password123", "customerType", "KUNDE",
                "firstName", "Test", "lastName", "User", "phoneNumber", "0123456789"));
        String response = mockMvc.perform(post("/api/register").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response);
    }

    private void promoteToAdmin(UUID userId) {
        User user = userRepository.findById(userId).orElseThrow();
        user.setRole(UserRole.ADMIN);
        userRepository.save(user);
    }

    /** Registers admin + member, books a room as the member and returns [adminAuth, memberAuth, paymentId]. */
    private String[] bookingSetup() throws Exception {
        String suffix = UUID.randomUUID().toString();
        JsonNode admin = register("admin-" + suffix + "@test.example");
        promoteToAdmin(UUID.fromString(admin.get("id").asText()));
        JsonNode member = register("member-" + suffix + "@test.example");
        String adminAuth = "Bearer " + admin.get("accessToken").asText();
        String memberAuth = "Bearer " + member.get("accessToken").asText();

        String roomBody = objectMapper.writeValueAsString(Map.of(
                "name", "Raum " + suffix, "capacity", 8, "location", "1. OG", "city", "Musterstadt",
                "description", "Ein heller Raum fuer Tests.", "pricePerDay", 100));
        String roomId = objectMapper.readTree(mockMvc.perform(post("/room/save")
                        .header("Authorization", adminAuth).contentType(MediaType.APPLICATION_JSON).content(roomBody))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("id").asText();

        String bookingBody = objectMapper.writeValueAsString(Map.of(
                "roomId", roomId, "userId", member.get("id").asText(),
                "startTime", "2027-03-01", "endTime", "2027-03-03"));
        String bookingResponse = mockMvc.perform(post("/booking/add")
                        .header("Authorization", memberAuth).contentType(MediaType.APPLICATION_JSON).content(bookingBody))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String bookingId = objectMapper.readTree(bookingResponse).get("bookingId").asText();

        String paymentResponse = mockMvc.perform(get("/payment/booking/" + bookingId).header("Authorization", memberAuth))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String paymentId = objectMapper.readTree(paymentResponse).get("id").asText();
        return new String[]{adminAuth, memberAuth, paymentId};
    }

    private Session session(String id, String url) {
        Session s = new Session();
        s.setId(id);
        s.setStatus("open");
        s.setUrl(url);
        return s;
    }

    @Test
    void parallelCheckoutCalls_createExactlyOneSession() throws Exception {
        String[] setup = bookingSetup();
        String memberAuth = setup[1];
        String paymentId = setup[2];

        when(stripeGateway.createSession(any())).thenAnswer(inv -> {
            Thread.sleep(400); // widen the race window: the second call must wait on the row lock
            return session("cs_parallel", "https://stripe.test/pay");
        });
        when(stripeGateway.retrieveSession("cs_parallel")).thenReturn(session("cs_parallel", "https://stripe.test/pay"));

        CountDownLatch start = new CountDownLatch(1);
        Callable<MvcResult> call = () -> {
            start.await();
            return mockMvc.perform(post("/payment/" + paymentId + "/checkout-session")
                    .header("Authorization", memberAuth)).andReturn();
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<MvcResult> a = pool.submit(call);
            Future<MvcResult> b = pool.submit(call);
            start.countDown();
            for (MvcResult r : List.of(a.get(), b.get())) {
                assertThat(r.getResponse().getStatus()).isEqualTo(201);
                assertThat(r.getResponse().getContentAsString()).contains("https://stripe.test/pay");
            }
        } finally {
            pool.shutdownNow();
        }

        verify(stripeGateway, times(1)).createSession(any());
    }

    @Test
    void duplicatesEndpoints_adminListsAndResolvesIdempotently_memberForbidden_unknownIs404() throws Exception {
        String[] setup = bookingSetup();
        String adminAuth = setup[0];
        String memberAuth = setup[1];
        Payment payment = paymentRepository.findById(UUID.fromString(setup[2])).orElseThrow();

        DuplicatePayment d = new DuplicatePayment();
        d.setPayment(payment);
        d.setStripeSessionId("cs_dup_" + UUID.randomUUID());
        d.setStripePaymentIntentId("pi_dup");
        d.setStripeEventId("evt_dup");
        d.setAmount(new BigDecimal("200.00"));
        d.setDetectedAt(Instant.now());
        d = duplicatePaymentRepository.save(d);

        mockMvc.perform(get("/payment/duplicates").header("Authorization", memberAuth))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/payment/duplicates")).andExpect(status().isUnauthorized());

        mockMvc.perform(get("/payment/duplicates").header("Authorization", adminAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id=='" + d.getId() + "')].paymentId").value(payment.getId().toString()))
                .andExpect(jsonPath("$[?(@.id=='" + d.getId() + "')].amount").value(200.0))
                .andExpect(jsonPath("$[?(@.id=='" + d.getId() + "')].customerEmail").isNotEmpty());

        mockMvc.perform(put("/payment/duplicates/" + d.getId() + "/resolve").header("Authorization", memberAuth))
                .andExpect(status().isForbidden());

        String first = mockMvc.perform(put("/payment/duplicates/" + d.getId() + "/resolve").header("Authorization", adminAuth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.resolvedAt").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        String second = mockMvc.perform(put("/payment/duplicates/" + d.getId() + "/resolve").header("Authorization", adminAuth))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(objectMapper.readTree(second).get("resolvedAt")).isEqualTo(objectMapper.readTree(first).get("resolvedAt"));

        mockMvc.perform(put("/payment/duplicates/" + UUID.randomUUID() + "/resolve").header("Authorization", adminAuth))
                .andExpect(status().isNotFound());
    }

    @Test
    void parallelWebhooksForDifferentSessions_markPaidOnceAndRecordOneDuplicate() throws Exception {
        UUID paymentId = UUID.fromString(bookingSetup()[2]);

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> futures = List.of("cs_a", "cs_b").stream().map(id -> pool.submit(() -> {
                start.await();
                paymentService.applyStripePayment(paymentId, session(id, "https://x"), "evt_" + id);
                return null;
            })).collect(java.util.stream.Collectors.toList());
            start.countDown();
            for (Future<?> f : futures) {
                f.get(); // would throw if markPaid ran twice (already paid / invoice collision)
            }
        } finally {
            pool.shutdownNow();
        }

        Payment payment = paymentRepository.findById(paymentId).orElseThrow();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(payment.getPaidStripeSessionId()).isIn("cs_a", "cs_b");
        List<DuplicatePayment> duplicates = duplicatePaymentRepository.findAll().stream()
                .filter(d -> d.getPayment().getId().equals(paymentId)).toList();
        assertThat(duplicates).hasSize(1);
        assertThat(duplicates.get(0).getStripeSessionId()).isIn("cs_a", "cs_b")
                .isNotEqualTo(payment.getPaidStripeSessionId());
    }
}
