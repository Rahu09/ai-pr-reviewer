package io.github.rahu09.orderservice.order;

import java.math.BigDecimal;
import java.util.Objects;

/** Identifies an order line: the same SKU at the same unit price (5.0 and 5.00 are the same price). */
final class LineKey {

	private final String sku;
	private final BigDecimal unitPrice;

	LineKey(String sku, BigDecimal unitPrice) {
		this.sku = Objects.requireNonNull(sku, "sku");
		this.unitPrice = Objects.requireNonNull(unitPrice, "unitPrice");
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof LineKey that && sku.equals(that.sku) && unitPrice.compareTo(that.unitPrice) == 0;
	}
}
