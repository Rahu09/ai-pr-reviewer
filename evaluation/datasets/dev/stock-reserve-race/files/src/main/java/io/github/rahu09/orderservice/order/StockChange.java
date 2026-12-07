package io.github.rahu09.orderservice.order;

import jakarta.validation.constraints.Positive;

/** A number of units delivered to or reserved from stock. */
public record StockChange(@Positive int quantity) {
}
