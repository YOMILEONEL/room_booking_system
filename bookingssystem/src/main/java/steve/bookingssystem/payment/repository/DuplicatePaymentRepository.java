package steve.bookingssystem.payment.repository;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import steve.bookingssystem.payment.model.DuplicatePayment;

import java.util.List;
import java.util.UUID;

@Repository
public interface DuplicatePaymentRepository extends JpaRepository<DuplicatePayment, UUID> {
    boolean existsByStripeSessionId(String stripeSessionId);

    // Fetches everything DuplicatePaymentDTO.from touches in one query (no N+1 per row).
    @EntityGraph(attributePaths = {"payment.booking.room", "payment.booking.user"})
    List<DuplicatePayment> findAllByOrderByDetectedAtDesc();
}
