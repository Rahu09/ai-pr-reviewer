package io.github.rahu09.orderservice.order;

import java.util.UUID;

/** What the payment service knows about an order's payment (PENDING, CAPTURED, FAILED). */
public record PaymentStatus(UUID orderId, String state) {
}
