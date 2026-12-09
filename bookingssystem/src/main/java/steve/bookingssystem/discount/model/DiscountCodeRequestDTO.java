package steve.bookingssystem.discount.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

@Data
public class DiscountCodeRequestDTO {

    @NotBlank
    private String code;

    @NotNull
    private DiscountType type;

    @NotNull
    @Positive
    private BigDecimal value;

    @NotNull
    private LocalDate validFrom;

    @NotNull
    private LocalDate validUntil;

    private boolean active = true;

    // Optional: e-mail of the customer the code is bound to. Blank/missing = general code.
    @Size(max = 255)
    private String customerEmail;

    public DiscountCode toEntity() {
        DiscountCode discountCode = new DiscountCode();
        discountCode.setCode(code);
        discountCode.setType(type);
        discountCode.setValue(value);
        discountCode.setValidFrom(validFrom);
        discountCode.setValidUntil(validUntil);
        discountCode.setActive(active);
        return discountCode;
    }
}
