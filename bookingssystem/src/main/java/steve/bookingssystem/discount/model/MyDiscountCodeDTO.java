package steve.bookingssystem.discount.model;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

// Deliberately minimal: what a customer sees about their own personal codes - no ids of other
// entities, no booking or customer data.
@Data
public class MyDiscountCodeDTO {

    private String code;
    private DiscountType type;
    private BigDecimal value;
    private LocalDate validFrom;
    private LocalDate validUntil;
    private DiscountCodeStatus status;

    public MyDiscountCodeDTO(String code, DiscountType type, BigDecimal value,
                             LocalDate validFrom, LocalDate validUntil, DiscountCodeStatus status) {
        this.code = code;
        this.type = type;
        this.value = value;
        this.validFrom = validFrom;
        this.validUntil = validUntil;
        this.status = status;
    }

    public static MyDiscountCodeDTO from(DiscountCode discountCode, LocalDate today) {
        return new MyDiscountCodeDTO(
                discountCode.getCode(),
                discountCode.getType(),
                discountCode.getValue(),
                discountCode.getValidFrom(),
                discountCode.getValidUntil(),
                discountCode.statusOn(today)
        );
    }
}
