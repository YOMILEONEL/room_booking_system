package steve.bookingssystem.discount.repository;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import steve.bookingssystem.booking.model.Booking;
import steve.bookingssystem.discount.model.DiscountCode;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface DiscountCodeRepository extends JpaRepository<DiscountCode, UUID> {
    Optional<DiscountCode> findByCode(String code);

    // Fetch the associations the response DTO needs in one query (no N+1, no reliance on open-in-view).
    @EntityGraph(attributePaths = {"customer", "consumedByBooking"})
    List<DiscountCode> findAllByOrderByValidUntilDesc();

    List<DiscountCode> findByConsumedByBooking(Booking booking);

    // Own, not yet consumed, active and not yet expired codes (status ACTIVE or SCHEDULED).
    List<DiscountCode> findByCustomer_IdAndConsumedAtIsNullAndActiveTrueAndValidUntilGreaterThanEqualOrderByValidUntilAsc(
            UUID customerId, LocalDate today);

    // Atomic redemption: only one of several concurrent callers gets a row count of 1. The
    // booking must already be persisted; flushAutomatically makes sure its insert reaches the
    // DB before this update references it.
    @Modifying(flushAutomatically = true)
    @Query("update DiscountCode d set d.consumedAt = :consumedAt, d.consumedByBooking = :booking "
            + "where d.id = :id and d.consumedAt is null and d.active = true "
            + "and d.validFrom <= :today and d.validUntil >= :today")
    int markConsumed(@Param("id") UUID id, @Param("consumedAt") Instant consumedAt,
                     @Param("booking") Booking booking, @Param("today") LocalDate today);
}
