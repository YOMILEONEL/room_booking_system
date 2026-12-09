package steve.bookingssystem.discount.service;

import steve.bookingssystem.booking.model.Booking;
import steve.bookingssystem.discount.model.DiscountCode;
import steve.bookingssystem.user.model.User;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public interface DiscountCodeService {
    DiscountCode create(DiscountCode discountCode, String customerEmail);
    List<DiscountCode> findAll();
    List<DiscountCode> findMine();
    void delete(UUID id);

    /**
     * Redeems a code for the booked customer and the (already persisted) booking: validates it,
     * for customer-bound codes atomically marks it consumed, and returns the discounted amount.
     */
    BigDecimal redeemDiscount(String code, BigDecimal amount, User bookedUser, Booking booking);

    /** Frees a customer-bound code that was consumed by this booking (before it is deleted). */
    void releaseForBooking(Booking booking);
}
