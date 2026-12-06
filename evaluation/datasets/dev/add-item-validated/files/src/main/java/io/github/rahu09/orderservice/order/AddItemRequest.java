package io.github.rahu09.orderservice.order;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;

public record AddItemRequest(@NotBlank String sku, @Positive int quantity, @NotNull @Positive BigDecimal unitPrice) {
}
