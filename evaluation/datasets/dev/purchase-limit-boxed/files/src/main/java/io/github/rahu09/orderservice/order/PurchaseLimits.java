package io.github.rahu09.orderservice.order;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** Some SKUs can be ordered only a limited number of times per customer (free samples, the yearly daily box). */
@Component
public class PurchaseLimits {

	private static final Map<String, Integer> MAX_ORDERS_PER_CUSTOMER = Map.of(
			"sku-free-sample", 1,
			"sku-daily-box", 365);

	private final Map<String, Integer> ordersPlaced = new ConcurrentHashMap<>();

	/** Counts one more order of {@code sku} for the customer, or fails when the customer has reached the limit. */
	public void claim(String customerId, String sku) {
		Integer max = MAX_ORDERS_PER_CUSTOMER.get(sku);
		if (max == null) {
			return;
		}
		ordersPlaced.compute(customerId + "/" + sku, (_, placed) -> {
			Integer count = placed == null ? 0 : placed;
			if (count == max) {
				throw new PurchaseLimitException(sku, max);
			}
			return count + 1;
		});
	}
}
