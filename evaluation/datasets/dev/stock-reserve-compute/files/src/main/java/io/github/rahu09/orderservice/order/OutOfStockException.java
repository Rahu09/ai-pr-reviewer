package io.github.rahu09.orderservice.order;

public class OutOfStockException extends RuntimeException {

	public OutOfStockException(String sku, int requested, int available) {
		super("Cannot reserve %d of %s: only %d left".formatted(requested, sku, available));
	}
}
