package steve.bookingssystem.discount.model;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;
import steve.bookingssystem.booking.model.Booking;
import steve.bookingssystem.user.model.User;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Data
@Entity
@Table(name = "discount_codes")
public class DiscountCode {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @NotBlank
    @Column(nullable = false, unique = true)
    private String code;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private DiscountType type;

    @NotNull
    @Positive
    @Column(name = "discount_value", nullable = false, precision = 10, scale = 2)
    private BigDecimal value;

    @NotNull
    private LocalDate validFrom;

    @NotNull
    private LocalDate validUntil;

    @Column(nullable = false)
    private boolean active = true;

    // Optional: bound to exactly one customer (null = general code, redeemable by anyone).
    @ManyToOne(fetch = FetchType.LAZY, optional = true)
    @JoinColumn(name = "customer_id")
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private User customer;

    // Set atomically when a customer-bound code is redeemed by a booking, cleared again when
    // that (unpaid) booking is deleted.
    @Column(name = "consumed_at")
    private Instant consumedAt;

    @ManyToOne(fetch = FetchType.LAZY, optional = true)
    @JoinColumn(name = "consumed_by_booking_id")
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private Booking consumedByBooking;

    // Server-side status, checked in exactly this order.
    public DiscountCodeStatus statusOn(LocalDate today) {
        if (!active) {
            return DiscountCodeStatus.INACTIVE;
        }
        if (consumedAt != null) {
            return DiscountCodeStatus.CONSUMED;
        }
        if (validUntil.isBefore(today)) {
            return DiscountCodeStatus.EXPIRED;
        }
        if (validFrom.isAfter(today)) {
            return DiscountCodeStatus.SCHEDULED;
        }
        return DiscountCodeStatus.ACTIVE;
    }

}
