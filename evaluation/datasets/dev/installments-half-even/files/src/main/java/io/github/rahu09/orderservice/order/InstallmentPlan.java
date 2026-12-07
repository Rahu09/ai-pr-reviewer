package io.github.rahu09.orderservice.order;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** How an order total is split into monthly installments. */
public record InstallmentPlan(UUID orderId, BigDecimal total, List<BigDecimal> installments) {

	public InstallmentPlan {
		installments = List.copyOf(installments);
	}
}
