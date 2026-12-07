package io.github.rahu09.orderservice.order;

/** Sends a message to a customer (e-mail or push, depending on the customer's settings). */
public interface NotificationClient {

	/** @throws NotificationFailedException when the provider is unavailable; the caller may retry */
	void send(String customerId, String message);
}
