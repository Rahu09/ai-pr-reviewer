package io.github.rahu09.orderservice.order;

public class NoOrdersForCustomerException extends RuntimeException {

	public NoOrdersForCustomerException(String customerId) {
		super("Customer %s has no orders".formatted(customerId));
	}
}
