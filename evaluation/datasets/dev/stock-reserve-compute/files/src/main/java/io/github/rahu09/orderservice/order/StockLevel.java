package io.github.rahu09.orderservice.order;

/** Units of a SKU that can still be reserved. */
public record StockLevel(String sku, int available) {
}
