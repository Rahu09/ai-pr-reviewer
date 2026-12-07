package io.github.rahu09.orderservice.order;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Identifies an order line: the same SKU at the same unit price (5.0 and 5.00 are the same price). The price is
 * normalised so that the record's equals and hashCode treat both scales as one key.
 */
record LineKey(String sku, BigDecimal unitPrice) {

	LineKey {
		Objects.requireNonNull(sku, "sku");
		unitPrice = Objects.requireNonNull(unitPrice, "unitPrice").stripTrailingZeros();
	}
}
