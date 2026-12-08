package steve.bookingssystem.payment.model;

import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Data
public class DuplicatePaymentDTO {

    private UUID id;
    private UUID paymentId;
    private UUID bookingId;
    private String roomName;
    private String customerEmail;
    private String customerName;
    private BigDecimal amount;
    private String stripeSessionId;
    private String stripePaymentIntentId;
    private String stripeEventId;
    private Instant detectedAt;
    private Instant resolvedAt;

    public static DuplicatePaymentDTO from(DuplicatePayment d) {
        if (d == null) {
            return null;
        }
        DuplicatePaymentDTO dto = new DuplicatePaymentDTO();
        dto.id = d.getId();
        dto.paymentId = d.getPayment().getId();
        var booking = d.getPayment().getBooking();
        if (booking != null) {
            dto.bookingId = booking.getBookingId();
            dto.roomName = booking.getRoom() != null ? booking.getRoom().getName() : null;
            if (booking.getUser() != null) {
                dto.customerEmail = booking.getUser().getEmail();
                dto.customerName = booking.getUser().getDisplayName();
            }
        }
        dto.amount = d.getAmount();
        dto.stripeSessionId = d.getStripeSessionId();
        dto.stripePaymentIntentId = d.getStripePaymentIntentId();
        dto.stripeEventId = d.getStripeEventId();
        dto.detectedAt = d.getDetectedAt();
        dto.resolvedAt = d.getResolvedAt();
        return dto;
    }
}
