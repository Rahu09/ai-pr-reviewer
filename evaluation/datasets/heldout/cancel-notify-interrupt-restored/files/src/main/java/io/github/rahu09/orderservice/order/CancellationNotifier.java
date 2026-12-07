package io.github.rahu09.orderservice.order;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Tells the customer that an order was cancelled, retrying a few times when the provider is unavailable. */
@Component
public class CancellationNotifier {

	private static final Logger log = LoggerFactory.getLogger(CancellationNotifier.class);
	private static final int ATTEMPTS = 3;
	private static final Duration BACKOFF = Duration.ofMillis(200);

	private final NotificationClient client;

	public CancellationNotifier(NotificationClient client) {
		this.client = client;
	}

	public void orderCancelled(Order order) {
		for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
			try {
				client.send(order.customerId(), "Your order %s was cancelled.".formatted(order.id()));
				return;
			} catch (NotificationFailedException e) {
				log.warn("Notification for order {} failed (attempt {} of {})", order.id(), attempt, ATTEMPTS);
				try {
					Thread.sleep(BACKOFF.multipliedBy(attempt));
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					log.warn("Interrupted; not retrying the notification for order {}", order.id());
					return;
				}
			}
		}
		log.error("Giving up notifying the customer of order {}", order.id());
	}
}
