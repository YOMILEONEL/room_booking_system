package steve.bookingssystem.discount.model;

import lombok.Data;
import steve.bookingssystem.user.model.User;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Data
public class DiscountCodeResponseDTO {

    private UUID id;
    private String code;
    private DiscountType type;
    private BigDecimal value;
    private LocalDate validFrom;
    private LocalDate validUntil;
    private boolean active;
    private UUID customerId;
    private String customerEmail;
    private String customerName;
    private Instant consumedAt;
    private UUID consumedByBookingId;
    private DiscountCodeStatus status;

    public static DiscountCodeResponseDTO from(DiscountCode discountCode) {
        return from(discountCode, LocalDate.now());
    }

    public static DiscountCodeResponseDTO from(DiscountCode discountCode, LocalDate today) {
        DiscountCodeResponseDTO dto = new DiscountCodeResponseDTO();
        dto.id = discountCode.getId();
        dto.code = discountCode.getCode();
        dto.type = discountCode.getType();
        dto.value = discountCode.getValue();
        dto.validFrom = discountCode.getValidFrom();
        dto.validUntil = discountCode.getValidUntil();
        dto.active = discountCode.isActive();
        User customer = discountCode.getCustomer();
        if (customer != null) {
            dto.customerId = customer.getId();
            dto.customerEmail = customer.getEmail();
            dto.customerName = customer.getDisplayName();
        }
        dto.consumedAt = discountCode.getConsumedAt();
        if (discountCode.getConsumedByBooking() != null) {
            dto.consumedByBookingId = discountCode.getConsumedByBooking().getBookingId();
        }
        dto.status = discountCode.statusOn(today);
        return dto;
    }
}
