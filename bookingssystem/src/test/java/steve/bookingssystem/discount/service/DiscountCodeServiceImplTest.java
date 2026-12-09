package steve.bookingssystem.discount.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import steve.bookingssystem.booking.model.Booking;
import steve.bookingssystem.discount.model.DiscountCode;
import steve.bookingssystem.discount.model.DiscountCodeStatus;
import steve.bookingssystem.exception.BookingConflictException;
import steve.bookingssystem.user.model.CustomerType;
import steve.bookingssystem.user.model.User;
import steve.bookingssystem.user.model.UserRole;
import steve.bookingssystem.user.repository.UserRepository;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import steve.bookingssystem.discount.model.DiscountType;
import steve.bookingssystem.discount.repository.DiscountCodeRepository;
import steve.bookingssystem.security.AuthorizationService;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DiscountCodeServiceImplTest {

    @Mock
    private DiscountCodeRepository discountCodeRepository;
    @Mock
    private AuthorizationService authorizationService;

    @Mock
    private UserRepository userRepository;

    @InjectMocks
    private DiscountCodeServiceImpl discountCodeService;

    private DiscountCode code(DiscountType type, String value, LocalDate from, LocalDate until, boolean active) {
        DiscountCode discountCode = new DiscountCode();
        discountCode.setCode("CODE");
        discountCode.setType(type);
        discountCode.setValue(new BigDecimal(value));
        discountCode.setValidFrom(from);
        discountCode.setValidUntil(until);
        discountCode.setActive(active);
        return discountCode;
    }

    @Test
    void redeemGeneral_percentReducesAmount() {
        when(discountCodeRepository.findByCode("CODE")).thenReturn(Optional.of(
                code(DiscountType.PERCENT, "10", LocalDate.now().minusDays(1), LocalDate.now().plusDays(1), true)));

        BigDecimal result = discountCodeService.redeemDiscount("CODE", new BigDecimal("200.00"), user(UserRole.MEMBER, CustomerType.KUNDE), booking());

        assertThat(result).isEqualByComparingTo("180.00");
    }

    @Test
    void redeemGeneral_percentRoundsToTwoDecimals() {
        when(discountCodeRepository.findByCode("CODE")).thenReturn(Optional.of(
                code(DiscountType.PERCENT, "10", LocalDate.now().minusDays(1), LocalDate.now().plusDays(1), true)));

        // 99.99 * 0.9 = 89.991 - would carry a third decimal without rounding.
        BigDecimal result = discountCodeService.redeemDiscount("CODE", new BigDecimal("99.99"), user(UserRole.MEMBER, CustomerType.KUNDE), booking());

        assertThat(result).isEqualByComparingTo("89.99");
        assertThat(result.scale()).isEqualTo(2);
    }

    @Test
    void redeemGeneral_absoluteIsCappedAtZero() {
        when(discountCodeRepository.findByCode("CODE")).thenReturn(Optional.of(
                code(DiscountType.ABSOLUTE, "500", LocalDate.now().minusDays(1), LocalDate.now().plusDays(1), true)));

        BigDecimal result = discountCodeService.redeemDiscount("CODE", new BigDecimal("100.00"), user(UserRole.MEMBER, CustomerType.KUNDE), booking());

        assertThat(result).isEqualByComparingTo("0");
    }

    @Test
    void redeemGeneral_rejectsExpiredCode() {
        when(discountCodeRepository.findByCode("CODE")).thenReturn(Optional.of(
                code(DiscountType.PERCENT, "10", LocalDate.now().minusDays(10), LocalDate.now().minusDays(1), true)));

        assertThatThrownBy(() -> discountCodeService.redeemDiscount("CODE", new BigDecimal("100.00"), user(UserRole.MEMBER, CustomerType.KUNDE), booking()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void redeemGeneral_rejectsNotYetValidCode() {
        when(discountCodeRepository.findByCode("CODE")).thenReturn(Optional.of(
                code(DiscountType.PERCENT, "10", LocalDate.now().plusDays(1), LocalDate.now().plusDays(10), true)));

        assertThatThrownBy(() -> discountCodeService.redeemDiscount("CODE", new BigDecimal("100.00"), user(UserRole.MEMBER, CustomerType.KUNDE), booking()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void redeemGeneral_rejectsInactiveCode() {
        when(discountCodeRepository.findByCode("CODE")).thenReturn(Optional.of(
                code(DiscountType.PERCENT, "10", LocalDate.now().minusDays(1), LocalDate.now().plusDays(1), false)));

        assertThatThrownBy(() -> discountCodeService.redeemDiscount("CODE", new BigDecimal("100.00"), user(UserRole.MEMBER, CustomerType.KUNDE), booking()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void redeemGeneral_rejectsUnknownCode() {
        when(discountCodeRepository.findByCode("MISSING")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> discountCodeService.redeemDiscount("MISSING", new BigDecimal("100.00"), user(UserRole.MEMBER, CustomerType.KUNDE), booking()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- customer-bound codes -------------------------------------------------------------

    private User user(UserRole role, CustomerType type) {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setEmail("u-" + user.getId() + "@test.example");
        user.setRole(role);
        user.setCustomerType(type);
        return user;
    }

    private DiscountCode boundCode(User customer) {
        DiscountCode c = code(DiscountType.PERCENT, "10", LocalDate.now().minusDays(1), LocalDate.now().plusDays(1), true);
        c.setId(UUID.randomUUID());
        c.setCustomer(customer);
        return c;
    }

    private Booking booking() {
        Booking b = new Booking();
        b.setBookingId(UUID.randomUUID());
        return b;
    }

    @Test
    void redeem_generalCodeIsReusableAndNeverConsumed() {
        DiscountCode general = code(DiscountType.PERCENT, "10", LocalDate.now().minusDays(1), LocalDate.now().plusDays(1), true);
        when(discountCodeRepository.findByCode("CODE")).thenReturn(Optional.of(general));
        User user = user(UserRole.MEMBER, CustomerType.KUNDE);

        BigDecimal first = discountCodeService.redeemDiscount("CODE", new BigDecimal("100.00"), user, booking());
        BigDecimal second = discountCodeService.redeemDiscount("CODE", new BigDecimal("100.00"), user, booking());

        assertThat(first).isEqualByComparingTo("90.00");
        assertThat(second).isEqualByComparingTo("90.00");
        verify(discountCodeRepository, never()).markConsumed(any(), any(), any(), any());
    }

    @Test
    void redeem_boundCodeWorksOnceForRightCustomer_thenIsRejected() {
        User customer = user(UserRole.MEMBER, CustomerType.KUNDE);
        DiscountCode bound = boundCode(customer);
        when(discountCodeRepository.findByCode("CODE")).thenReturn(Optional.of(bound));
        Booking booking = booking();
        when(discountCodeRepository.markConsumed(any(), any(), any(), any())).thenReturn(1);

        BigDecimal result = discountCodeService.redeemDiscount("CODE", new BigDecimal("100.00"), customer, booking);
        assertThat(result).isEqualByComparingTo("90.00");
        verify(discountCodeRepository).markConsumed(any(UUID.class), any(Instant.class), any(Booking.class), any(LocalDate.class));

        bound.setConsumedAt(Instant.now());
        assertThatThrownBy(() -> discountCodeService.redeemDiscount("CODE", new BigDecimal("100.00"), customer, booking()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void redeem_foreignCustomerGetsSameMessageAsUnknownCode() {
        DiscountCode bound = boundCode(user(UserRole.MEMBER, CustomerType.KUNDE));
        when(discountCodeRepository.findByCode("CODE")).thenReturn(Optional.of(bound));
        when(discountCodeRepository.findByCode("CODE2")).thenReturn(Optional.empty());
        User other = user(UserRole.MEMBER, CustomerType.KUNDE);

        assertThatThrownBy(() -> discountCodeService.redeemDiscount("CODE", new BigDecimal("100.00"), other, booking()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Unknown discount code: CODE");
        assertThatThrownBy(() -> discountCodeService.redeemDiscount("CODE2", new BigDecimal("100.00"), other, booking()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Unknown discount code: CODE2");
        verify(discountCodeRepository, never()).markConsumed(any(), any(), any(), any());
    }

    @Test
    void redeem_expiredBoundCodeIsRejected() {
        User customer = user(UserRole.MEMBER, CustomerType.KUNDE);
        DiscountCode bound = boundCode(customer);
        bound.setValidFrom(LocalDate.now().minusDays(10));
        bound.setValidUntil(LocalDate.now().minusDays(1));
        when(discountCodeRepository.findByCode("CODE")).thenReturn(Optional.of(bound));

        assertThatThrownBy(() -> discountCodeService.redeemDiscount("CODE", new BigDecimal("100.00"), customer, booking()))
                .isInstanceOf(IllegalArgumentException.class);
        verify(discountCodeRepository, never()).markConsumed(any(), any(), any(), any());
    }

    @Test
    void redeem_lostRaceOnConditionalUpdateIsRejected() {
        User customer = user(UserRole.MEMBER, null);
        when(discountCodeRepository.findByCode("CODE")).thenReturn(Optional.of(boundCode(customer)));
        when(discountCodeRepository.markConsumed(any(), any(), any(), any())).thenReturn(0);

        assertThatThrownBy(() -> discountCodeService.redeemDiscount("CODE", new BigDecimal("100.00"), customer, booking()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void releaseForBooking_clearsConsumption() {
        DiscountCode bound = boundCode(user(UserRole.MEMBER, CustomerType.KUNDE));
        Booking booking = booking();
        bound.setConsumedAt(Instant.now());
        bound.setConsumedByBooking(booking);
        when(discountCodeRepository.findByConsumedByBooking(booking)).thenReturn(List.of(bound));

        discountCodeService.releaseForBooking(booking);

        assertThat(bound.getConsumedAt()).isNull();
        assertThat(bound.getConsumedByBooking()).isNull();
        verify(discountCodeRepository).saveAllAndFlush(List.of(bound));
    }

    @Test
    void status_coversAllFiveCasesInOrder() {
        LocalDate today = LocalDate.of(2026, 6, 15);
        DiscountCode c = code(DiscountType.PERCENT, "10", today.minusDays(1), today.plusDays(1), true);
        assertThat(c.statusOn(today)).isEqualTo(DiscountCodeStatus.ACTIVE);

        c.setValidFrom(today.plusDays(1));
        assertThat(c.statusOn(today)).isEqualTo(DiscountCodeStatus.SCHEDULED);

        c.setValidFrom(today.minusDays(10));
        c.setValidUntil(today.minusDays(1));
        assertThat(c.statusOn(today)).isEqualTo(DiscountCodeStatus.EXPIRED);

        c.setConsumedAt(Instant.now());
        assertThat(c.statusOn(today)).isEqualTo(DiscountCodeStatus.CONSUMED);

        c.setActive(false);
        assertThat(c.statusOn(today)).isEqualTo(DiscountCodeStatus.INACTIVE);
    }

    @Test
    void create_rejectsUnknownCustomerEmail() {
        when(userRepository.findByEmail("nobody@test.example")).thenReturn(null);
        DiscountCode c = code(DiscountType.PERCENT, "10", LocalDate.now(), LocalDate.now().plusDays(5), true);

        assertThatThrownBy(() -> discountCodeService.create(c, "nobody@test.example"))
                .isInstanceOf(IllegalArgumentException.class);
        verify(discountCodeRepository, never()).save(any());
    }

    @Test
    void create_rejectsAdminAndOrganisationAsCustomer() {
        User admin = user(UserRole.ADMIN, null);
        User org = user(UserRole.MEMBER, CustomerType.ORGANISATION);
        when(userRepository.findByEmail("admin@test.example")).thenReturn(admin);
        when(userRepository.findByEmail("org@test.example")).thenReturn(org);
        DiscountCode c = code(DiscountType.PERCENT, "10", LocalDate.now(), LocalDate.now().plusDays(5), true);

        assertThatThrownBy(() -> discountCodeService.create(c, "admin@test.example"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> discountCodeService.create(c, "org@test.example"))
                .isInstanceOf(IllegalArgumentException.class);
        verify(discountCodeRepository, never()).save(any());
    }

    @Test
    void create_bindsCustomerWithoutCustomerType() {
        User legacy = user(UserRole.MEMBER, null);
        when(userRepository.findByEmail("legacy@test.example")).thenReturn(legacy);
        when(discountCodeRepository.save(any(DiscountCode.class))).thenAnswer(i -> i.getArgument(0));
        DiscountCode c = code(DiscountType.PERCENT, "10", LocalDate.now(), LocalDate.now().plusDays(5), true);

        DiscountCode saved = discountCodeService.create(c, " legacy@test.example ");

        assertThat(saved.getCustomer()).isSameAs(legacy);
    }

    @Test
    void delete_consumedCodeIsConflict() {
        DiscountCode consumed = boundCode(user(UserRole.MEMBER, CustomerType.KUNDE));
        consumed.setConsumedAt(Instant.now());
        when(discountCodeRepository.findById(consumed.getId())).thenReturn(Optional.of(consumed));

        assertThatThrownBy(() -> discountCodeService.delete(consumed.getId()))
                .isInstanceOf(BookingConflictException.class);
        verify(discountCodeRepository, never()).delete(any());
    }
}
