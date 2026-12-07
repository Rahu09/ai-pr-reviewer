package io.github.rahu09.orderservice.order;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CancellationNotifierTest {

	private final Order order = new Order(UUID.randomUUID(), "c-1", List.of(new OrderItem("sku-1", 1, new BigDecimal("5.00"))),
			OrderStatus.CANCELLED, Instant.now());

	@Test
	void retriesUntilTheProviderAccepts() {
		AtomicInteger calls = new AtomicInteger();
		var notifier = new CancellationNotifier((_, _) -> {
			if (calls.incrementAndGet() == 1) {
				throw new NotificationFailedException("provider unavailable");
			}
		});

		notifier.orderCancelled(order);

		assertThat(calls).hasValue(2);
	}

	@Test
	void givesUpAfterThreeAttempts() {
		AtomicInteger calls = new AtomicInteger();
		var notifier = new CancellationNotifier((_, _) -> {
			calls.incrementAndGet();
			throw new NotificationFailedException("provider unavailable");
		});

		notifier.orderCancelled(order);

		assertThat(calls).hasValue(3);
	}
}
