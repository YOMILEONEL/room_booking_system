package steve.bookingssystem.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import steve.bookingssystem.booking.repository.BookingRepository;
import steve.bookingssystem.payment.repository.PaymentRepository;
import steve.bookingssystem.user.model.User;
import steve.bookingssystem.user.model.UserRole;
import steve.bookingssystem.user.repository.UserRepository;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CustomerBoundDiscountCodeIntegrationTest {

    private static final String NEUTRAL_UNKNOWN = "Unknown discount code: ";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private BookingRepository bookingRepository;
    @Autowired
    private PaymentRepository paymentRepository;

    private record Account(String id, String email, String auth) {
    }

    private Account register(String prefix, String customerType) throws Exception {
        String email = prefix + "-" + UUID.randomUUID() + "@test.example";
        Map<String, Object> body = new HashMap<>(Map.of(
                "email", email, "password", "password123", "customerType", customerType,
                "firstName", "Test", "lastName", "User", "phoneNumber", "0123456789"));
        if ("ORGANISATION".equals(customerType)) {
            body.put("organisationName", "Org GmbH");
        }
        String response = mockMvc.perform(post("/api/register").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode json = objectMapper.readTree(response);
        return new Account(json.get("id").asText(), email, "Bearer " + json.get("accessToken").asText());
    }

    private Account registerAdmin() throws Exception {
        Account admin = register("admin", "KUNDE");
        User user = userRepository.findById(UUID.fromString(admin.id())).orElseThrow();
        user.setRole(UserRole.ADMIN);
        userRepository.save(user);
        return admin;
    }

    private String createRoom(Account admin) throws Exception {
        String roomBody = objectMapper.writeValueAsString(Map.of(
                "name", "Raum " + UUID.randomUUID(), "capacity", 8, "location", "1. OG", "city", "Musterstadt",
                "description", "Ein heller Raum fuer Tests.", "pricePerDay", 100));
        return objectMapper.readTree(mockMvc.perform(post("/room/save")
                        .header("Authorization", admin.auth()).contentType(MediaType.APPLICATION_JSON).content(roomBody))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("id").asText();
    }

    private ResultActions createCode(Account admin, String code, String customerEmail, LocalDate from, LocalDate until)
            throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("code", code);
        body.put("type", "PERCENT");
        body.put("value", 10);
        body.put("validFrom", from.toString());
        body.put("validUntil", until.toString());
        if (customerEmail != null) {
            body.put("customerEmail", customerEmail);
        }
        return mockMvc.perform(post("/discount-code").header("Authorization", admin.auth())
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)));
    }

    private String createCodeOk(Account admin, String customerEmail) throws Exception {
        String code = "C" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        createCode(admin, code, customerEmail, LocalDate.now().minusDays(1), LocalDate.now().plusDays(30))
                .andExpect(status().isCreated());
        return code;
    }

    private ResultActions adminAdd(Account admin, String customerEmail, String roomId, String start, String end,
                                   String code) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("customerEmail", customerEmail);
        body.put("roomId", roomId);
        body.put("startTime", start);
        body.put("endTime", end);
        if (code != null) {
            body.put("discountCode", code);
        }
        return mockMvc.perform(post("/booking/admin-add").header("Authorization", admin.auth())
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions customerAdd(Account customer, String roomId, String start, String end, String code)
            throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("userId", customer.id());
        body.put("roomId", roomId);
        body.put("startTime", start);
        body.put("endTime", end);
        if (code != null) {
            body.put("discountCode", code);
        }
        return mockMvc.perform(post("/booking/add").header("Authorization", customer.auth())
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)));
    }

    private JsonNode findCode(Account admin, String code) throws Exception {
        JsonNode all = objectMapper.readTree(mockMvc.perform(get("/discount-code").header("Authorization", admin.auth()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        for (JsonNode node : all) {
            if (code.equals(node.get("code").asText())) {
                return node;
            }
        }
        throw new AssertionError("Code not in list: " + code);
    }

    private JsonNode mine(Account account) throws Exception {
        return objectMapper.readTree(mockMvc.perform(get("/discount-code/mine").header("Authorization", account.auth()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private String bookingId(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString()).get("bookingId").asText();
    }

    @Test
    void adminBooksForCustomerWithTheirCode_consumes_andSecondTryIs400() throws Exception {
        Account admin = registerAdmin();
        Account customer = register("kunde", "KUNDE");
        String room1 = createRoom(admin);
        String room2 = createRoom(admin);
        String code = createCodeOk(admin, customer.email());

        JsonNode created = findCode(admin, code);
        assertThat(created.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(created.get("customerEmail").asText()).isEqualTo(customer.email());
        assertThat(created.get("customerId").asText()).isEqualTo(customer.id());
        assertThat(created.get("customerName").asText()).isEqualTo("Test User");
        assertThat(created.get("consumedAt").isNull()).isTrue();

        ResultActions booked = adminAdd(admin, customer.email(), room1, "2099-01-01", "2099-01-02", code)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.payment.amount").value(180.0));
        String bookingId = bookingId(booked);

        JsonNode consumed = findCode(admin, code);
        assertThat(consumed.get("status").asText()).isEqualTo("CONSUMED");
        assertThat(consumed.get("consumedAt").isNull()).isFalse();
        assertThat(consumed.get("consumedByBookingId").asText()).isEqualTo(bookingId);

        adminAdd(admin, customer.email(), room2, "2099-01-01", "2099-01-02", code)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(NEUTRAL_UNKNOWN + code));

        // consumed code can't be deleted
        mockMvc.perform(delete("/discount-code/" + consumed.get("id").asText()).header("Authorization", admin.auth()))
                .andExpect(status().isConflict());
    }

    @Test
    void foreignCustomerGetsSameMessageAsUnknownCode_andCodeStaysUnconsumed() throws Exception {
        Account admin = registerAdmin();
        Account owner = register("owner", "KUNDE");
        Account other = register("other", "KUNDE");
        String room = createRoom(admin);
        String code = createCodeOk(admin, owner.email());

        String foreignMessage = objectMapper.readTree(customerAdd(other, room, "2099-02-01", "2099-02-02", code)
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString()).get("error").asText();
        String unknownMessage = objectMapper.readTree(customerAdd(other, room, "2099-02-01", "2099-02-02", code + "X")
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString()).get("error").asText();

        assertThat(foreignMessage).isEqualTo(NEUTRAL_UNKNOWN + code);
        assertThat(unknownMessage).isEqualTo(NEUTRAL_UNKNOWN + code + "X");
        assertThat(findCode(admin, code).get("status").asText()).isEqualTo("ACTIVE");
        // the failed attempt rolled back its booking: the room is still free for the real owner
        customerAdd(owner, room, "2099-02-01", "2099-02-02", code).andExpect(status().isCreated());
    }

    @Test
    void customerWithTwoCodesRedeemsBothInTwoBookings() throws Exception {
        Account admin = registerAdmin();
        Account customer = register("kunde", "KUNDE");
        String room = createRoom(admin);
        String codeA = createCodeOk(admin, customer.email());
        String codeB = createCodeOk(admin, customer.email());

        assertThat(mine(customer)).hasSize(2);

        customerAdd(customer, room, "2099-03-01", "2099-03-01", codeA).andExpect(status().isCreated());
        customerAdd(customer, room, "2099-03-05", "2099-03-05", codeB).andExpect(status().isCreated());

        assertThat(findCode(admin, codeA).get("status").asText()).isEqualTo("CONSUMED");
        assertThat(findCode(admin, codeB).get("status").asText()).isEqualTo("CONSUMED");
        assertThat(mine(customer)).isEmpty();
    }

    @Test
    void deletingTheBookingFreesTheCodeAgain() throws Exception {
        Account admin = registerAdmin();
        Account customer = register("kunde", "KUNDE");
        String room = createRoom(admin);
        String code = createCodeOk(admin, customer.email());

        String bookingId = bookingId(customerAdd(customer, room, "2099-04-01", "2099-04-02", code)
                .andExpect(status().isCreated()));
        assertThat(mine(customer)).isEmpty();

        mockMvc.perform(delete("/booking/delete/" + bookingId).header("Authorization", customer.auth()))
                .andExpect(status().isOk());

        JsonNode freed = findCode(admin, code);
        assertThat(freed.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(freed.get("consumedAt").isNull()).isTrue();
        assertThat(freed.get("consumedByBookingId").isNull()).isTrue();
        JsonNode mine = mine(customer);
        assertThat(mine).hasSize(1);
        assertThat(mine.get(0).get("code").asText()).isEqualTo(code);

        customerAdd(customer, room, "2099-04-01", "2099-04-02", code).andExpect(status().isCreated());
    }

    @Test
    void mine_showsOnlyOwnActiveAndScheduledCodes_sortedByValidUntilAscending() throws Exception {
        Account admin = registerAdmin();
        Account customer = register("kunde", "KUNDE");
        Account other = register("other", "KUNDE");
        String room = createRoom(admin);
        LocalDate today = LocalDate.now();

        String later = "L" + UUID.randomUUID().toString().substring(0, 8);
        String sooner = "S" + UUID.randomUUID().toString().substring(0, 8);
        String scheduled = "P" + UUID.randomUUID().toString().substring(0, 8);
        String expired = "E" + UUID.randomUUID().toString().substring(0, 8);
        String foreign = "F" + UUID.randomUUID().toString().substring(0, 8);
        String general = "G" + UUID.randomUUID().toString().substring(0, 8);
        String used = "U" + UUID.randomUUID().toString().substring(0, 8);
        createCode(admin, later, customer.email(), today.minusDays(1), today.plusDays(40)).andExpect(status().isCreated());
        createCode(admin, sooner, customer.email(), today.minusDays(1), today.plusDays(5)).andExpect(status().isCreated());
        createCode(admin, scheduled, customer.email(), today.plusDays(10), today.plusDays(20)).andExpect(status().isCreated());
        createCode(admin, expired, customer.email(), today.minusDays(10), today.minusDays(1)).andExpect(status().isCreated());
        createCode(admin, foreign, other.email(), today.minusDays(1), today.plusDays(5)).andExpect(status().isCreated());
        createCode(admin, general, null, today.minusDays(1), today.plusDays(5)).andExpect(status().isCreated());
        createCode(admin, used, customer.email(), today.minusDays(1), today.plusDays(50)).andExpect(status().isCreated());
        customerAdd(customer, room, "2099-05-01", "2099-05-01", used).andExpect(status().isCreated());

        JsonNode mine = mine(customer);
        List<String> codes = new ArrayList<>();
        mine.forEach(n -> codes.add(n.get("code").asText()));
        assertThat(codes).containsExactly(sooner, scheduled, later);
        assertThat(mine.get(0).get("status").asText()).isEqualTo("ACTIVE");
        assertThat(mine.get(1).get("status").asText()).isEqualTo("SCHEDULED");
        // minimal DTO: only these fields
        List<String> fields = new ArrayList<>();
        mine.get(0).fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder("code", "type", "value", "validFrom", "validUntil", "status");
    }

    @Test
    void mine_requiresLogin_andAdminAndOrganisationGetEmptyList() throws Exception {
        Account admin = registerAdmin();
        Account org = register("org", "ORGANISATION");

        mockMvc.perform(get("/discount-code/mine")).andExpect(status().isUnauthorized());
        assertThat(mine(admin)).isEmpty();
        assertThat(mine(org)).isEmpty();
    }

    @Test
    void create_rejectsUnknownEmailAdminAndOrganisation_andNonAdminIsForbidden() throws Exception {
        Account admin = registerAdmin();
        Account org = register("org", "ORGANISATION");
        Account customer = register("kunde", "KUNDE");
        LocalDate today = LocalDate.now();

        createCode(admin, "X" + UUID.randomUUID().toString().substring(0, 8), "nobody-" + UUID.randomUUID() + "@test.example",
                today, today.plusDays(5)).andExpect(status().isBadRequest());
        createCode(admin, "X" + UUID.randomUUID().toString().substring(0, 8), admin.email(),
                today, today.plusDays(5)).andExpect(status().isBadRequest());
        createCode(admin, "X" + UUID.randomUUID().toString().substring(0, 8), org.email(),
                today, today.plusDays(5)).andExpect(status().isBadRequest());
        createCode(customer, "X" + UUID.randomUUID().toString().substring(0, 8), null,
                today, today.plusDays(5)).andExpect(status().isForbidden());
    }

    @Test
    void generalCodeStaysReusable() throws Exception {
        Account admin = registerAdmin();
        Account customer = register("kunde", "KUNDE");
        String room = createRoom(admin);
        String code = createCodeOk(admin, null);

        customerAdd(customer, room, "2099-06-01", "2099-06-01", code).andExpect(status().isCreated());
        customerAdd(customer, room, "2099-06-05", "2099-06-05", code).andExpect(status().isCreated());

        JsonNode general = findCode(admin, code);
        assertThat(general.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(general.get("customerId").isNull()).isTrue();
    }

    @Test
    void parallelRedemptionsOfTheSameCode_exactlyOneSucceeds() throws Exception {
        Account admin = registerAdmin();
        Account customer = register("kunde", "KUNDE");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 5; round++) {
                String roomA = createRoom(admin);
                String roomB = createRoom(admin);
                String code = createCodeOk(admin, customer.email());
                long paymentsBefore = paymentRepository.count();
                CountDownLatch start = new CountDownLatch(1);
                List<Future<Integer>> results = new ArrayList<>();
                for (String room : List.of(roomA, roomB)) {
                    results.add(pool.submit(() -> {
                        start.await();
                        MvcResult r = customerAdd(customer, room, "2099-07-01", "2099-07-02", code).andReturn();
                        return r.getResponse().getStatus();
                    }));
                }
                start.countDown();
                List<Integer> statuses = new ArrayList<>();
                for (Future<Integer> f : results) {
                    statuses.add(f.get());
                }
                assertThat(statuses).containsExactlyInAnyOrder(201, 400);
                assertThat(findCode(admin, code).get("status").asText()).isEqualTo("CONSUMED");
                // the loser rolled back completely: exactly one booking and one payment exist
                int bookings = bookingRepository.findOverlapping(UUID.fromString(roomA), LocalDate.of(2099, 7, 1), LocalDate.of(2099, 7, 2), null).size()
                        + bookingRepository.findOverlapping(UUID.fromString(roomB), LocalDate.of(2099, 7, 1), LocalDate.of(2099, 7, 2), null).size();
                assertThat(bookings).isEqualTo(1);
                assertThat(paymentRepository.count() - paymentsBefore).isEqualTo(1);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
