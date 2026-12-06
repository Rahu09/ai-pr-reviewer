package io.github.rahu09.orderservice.order;

import java.math.BigDecimal;

public record AddItemRequest(String sku, int quantity, BigDecimal unitPrice) {
}
