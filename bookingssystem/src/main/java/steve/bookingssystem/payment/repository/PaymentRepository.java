package steve.bookingssystem.payment.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import steve.bookingssystem.payment.model.Payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, UUID> {
    Optional<Payment> findByBooking_BookingId(UUID bookingId);

    // Row lock (SELECT ... FOR UPDATE) so two parallel "pay now" calls for the same payment run
    // one after the other - the second one then sees the session id the first one stored.
    // Must be called inside a transaction (StripeServiceImpl.createCheckoutSessionUrl).
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.id = :id")
    Optional<Payment> findByIdForUpdate(@Param("id") UUID id);

    // Half-open [start, end) instead of "between" (inclusive on both sides): the caller passes
    // the *start of the next period* as `end` (see AdminDashboardServiceImpl), so an inclusive
    // upper bound would double-count a payment paid at exactly that instant into both this
    // period and the next one.
    @Query("select coalesce(sum(p.amount), 0) from Payment p "
            + "where p.status = steve.bookingssystem.payment.model.PaymentStatus.PAID "
            + "and p.paidAt >= :start and p.paidAt < :end")
    BigDecimal sumRevenueBetween(@Param("start") Instant start, @Param("end") Instant end);
}
