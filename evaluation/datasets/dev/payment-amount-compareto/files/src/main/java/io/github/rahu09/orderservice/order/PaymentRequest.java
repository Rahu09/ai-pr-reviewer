package io.github.rahu09.orderservice.order;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;

/** The amount the customer pays; it must be exactly the order total. */
public record PaymentRequest(@NotNull @Positive BigDecimal amount) {
}
