package io.github.rahu09.orderservice.order;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

public record OrderSummary(UUID id, OrderStatus status, BigDecimal total) {

	public OrderSummary {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(status, "status");
		Objects.requireNonNull(total, "total");
	}

	static OrderSummary of(Order order) {
		return new OrderSummary(order.id(), order.status(), order.total());
	}
}
