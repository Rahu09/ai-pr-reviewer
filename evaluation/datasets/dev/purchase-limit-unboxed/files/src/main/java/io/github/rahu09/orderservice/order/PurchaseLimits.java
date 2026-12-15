package io.github.rahu09.orderservice.order;

import java.util.ArrayList;
import java.util.List;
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
			if (count >= max) {
				throw new PurchaseLimitException(sku, max);
			}
			return count + 1;
		});
	}

	/**
	 * Claims every SKU of one order, or none of them: when a later SKU is at its limit, the earlier claims are given
	 * back before the exception reaches the caller, so a rejected order never uses up the customer's other limits.
	 */
	public void claimAll(String customerId, List<String> skus) {
		List<String> claimed = new ArrayList<>();
		try {
			for (String sku : skus) {
				claim(customerId, sku);
				claimed.add(sku);
			}
		}
		catch (PurchaseLimitException e) {
			claimed.forEach(sku -> ordersPlaced.computeIfPresent(customerId + "/" + sku, (_, placed) -> placed - 1));
			throw e;
		}
	}

	/** How many orders of {@code sku} the customer has placed so far (for tests). */
	int placed(String customerId, String sku) {
		return ordersPlaced.getOrDefault(customerId + "/" + sku, 0);
	}
}
