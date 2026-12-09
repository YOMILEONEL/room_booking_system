package steve.bookingssystem.discount.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import steve.bookingssystem.booking.model.Booking;
import steve.bookingssystem.discount.model.DiscountCode;
import steve.bookingssystem.discount.model.DiscountType;
import steve.bookingssystem.discount.repository.DiscountCodeRepository;
import steve.bookingssystem.exception.BookingConflictException;
import steve.bookingssystem.exception.ResourceNotFoundException;
import steve.bookingssystem.security.AuthorizationService;
import steve.bookingssystem.user.model.CustomerType;
import steve.bookingssystem.user.model.User;
import steve.bookingssystem.user.model.UserRole;
import steve.bookingssystem.user.repository.UserRepository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Service
public class DiscountCodeServiceImpl implements DiscountCodeService {

    @Autowired
    private DiscountCodeRepository discountCodeRepository;
    @Autowired
    private AuthorizationService authorizationService;
    @Autowired
    private UserRepository userRepository;

    private static String unknownCodeMessage(String code) {
        return "Unknown discount code: " + code;
    }

    // "Customer" = a member that is not an organisation (KUNDE or no customerType set).
    private static boolean isCustomer(User user) {
        return user.getRole() == UserRole.MEMBER && user.getCustomerType() != CustomerType.ORGANISATION;
    }

    @Override
    public DiscountCode create(DiscountCode discountCode, String customerEmail) {
        authorizationService.requireAdmin();

        if (discountCode.getType() == DiscountType.PERCENT
                && discountCode.getValue().compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new IllegalArgumentException("A PERCENT discount cannot exceed 100");
        }

        if (customerEmail != null && !customerEmail.isBlank()) {
            User customer = userRepository.findByEmail(customerEmail.trim());
            if (customer == null) {
                throw new IllegalArgumentException("Kein Kunde mit dieser E-Mail-Adresse gefunden: " + customerEmail.trim());
            }
            if (!isCustomer(customer)) {
                throw new IllegalArgumentException(
                        "Rabattcodes können nur an Kunden-Konten gebunden werden (nicht an Admins oder Organisationen)");
            }
            discountCode.setCustomer(customer);
        }

        return discountCodeRepository.save(discountCode);
    }

    @Override
    public List<DiscountCode> findAll() {
        authorizationService.requireAdmin();
        return discountCodeRepository.findAllByOrderByValidUntilDesc();
    }

    @Override
    public List<DiscountCode> findMine() {
        User user = authorizationService.requireAuthenticatedUser();
        if (!isCustomer(user)) {
            return List.of();
        }
        // The query alone yields exactly status ACTIVE or SCHEDULED: active, not consumed, not expired.
        return discountCodeRepository
                .findByCustomer_IdAndConsumedAtIsNullAndActiveTrueAndValidUntilGreaterThanEqualOrderByValidUntilAsc(
                        user.getId(), LocalDate.now());
    }

    @Override
    public void delete(UUID id) {
        authorizationService.requireAdmin();
        DiscountCode discountCode = discountCodeRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Discount code not found: " + id));
        if (discountCode.getConsumedAt() != null) {
            throw new BookingConflictException("Ein eingelöster Rabattcode kann nicht gelöscht werden");
        }
        discountCodeRepository.delete(discountCode);
    }

    @Override
    @Transactional
    public BigDecimal redeemDiscount(String code, BigDecimal amount, User bookedUser, Booking booking) {
        DiscountCode discountCode = discountCodeRepository.findByCode(code)
                .orElseThrow(() -> new IllegalArgumentException(unknownCodeMessage(code)));

        User owner = discountCode.getCustomer();
        if (owner == null) {
            // General code: unchanged behaviour, reusable any number of times.
            assertCurrentlyValid(discountCode, code);
            return calculate(discountCode, amount);
        }

        // Ownership is checked before validity on purpose: a foreign customer always gets the
        // neutral message (never learns the code exists), only the rightful owner can see
        // "not currently valid" for an expired/inactive bound code.
        // Foreign or already consumed: exactly the same answer as for an unknown code, so
        // nothing leaks about the code's existence or owner.
        if (!owner.getId().equals(bookedUser.getId()) || discountCode.getConsumedAt() != null) {
            throw new IllegalArgumentException(unknownCodeMessage(code));
        }
        assertCurrentlyValid(discountCode, code);

        int updated = discountCodeRepository.markConsumed(discountCode.getId(), Instant.now(), booking, LocalDate.now());
        if (updated != 1) {
            // Lost the race against a concurrent redemption.
            throw new IllegalArgumentException(unknownCodeMessage(code));
        }
        return calculate(discountCode, amount);
    }

    @Override
    @Transactional
    public void releaseForBooking(Booking booking) {
        List<DiscountCode> consumed = discountCodeRepository.findByConsumedByBooking(booking);
        for (DiscountCode discountCode : consumed) {
            discountCode.setConsumedAt(null);
            discountCode.setConsumedByBooking(null);
        }
        if (!consumed.isEmpty()) {
            discountCodeRepository.saveAllAndFlush(consumed);
        }
    }

    private void assertCurrentlyValid(DiscountCode discountCode, String code) {
        LocalDate today = LocalDate.now();
        if (!discountCode.isActive()
                || today.isBefore(discountCode.getValidFrom())
                || today.isAfter(discountCode.getValidUntil())) {
            throw new IllegalArgumentException("Discount code is not currently valid: " + code);
        }
    }

    private BigDecimal calculate(DiscountCode discountCode, BigDecimal amount) {
        // Rounded to 2 decimals like CustomerType.applyPricing does - without this, the stored
        // payment amount could carry more fractional digits than what was shown/confirmed to the
        // customer (e.g. a 15% cut leaves an exact-but-unrounded value).
        BigDecimal value = discountCode.getValue();
        if (discountCode.getType() == DiscountType.PERCENT) {
            BigDecimal factor = BigDecimal.ONE.subtract(value.divide(BigDecimal.valueOf(100)));
            return amount.multiply(factor).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        }

        return amount.subtract(value).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
    }
}
