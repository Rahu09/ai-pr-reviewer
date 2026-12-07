package io.github.rahu09.orderservice.order;

public class PurchaseLimitException extends RuntimeException {

	public PurchaseLimitException(String sku, int max) {
		super("A customer can order %s at most %d times".formatted(sku, max));
	}
}
