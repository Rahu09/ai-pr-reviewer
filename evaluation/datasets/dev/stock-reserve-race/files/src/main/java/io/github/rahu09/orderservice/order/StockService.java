package io.github.rahu09.orderservice.order;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/** Units on hand per SKU. Reservations are made while orders are placed, from many request threads at once. */
@Service
public class StockService {

	private final Map<String, Integer> available = new ConcurrentHashMap<>();

	public StockLevel restock(String sku, int quantity) {
		return new StockLevel(sku, available.merge(sku, quantity, Integer::sum));
	}

	/** Takes {@code quantity} units of a SKU, or fails with {@link OutOfStockException} when fewer are left. */
	public StockLevel reserve(String sku, int quantity) {
		int left = available.getOrDefault(sku, 0);
		if (left < quantity) {
			throw new OutOfStockException(sku, quantity, left);
		}
		available.put(sku, left - quantity);
		return new StockLevel(sku, left - quantity);
	}

	public StockLevel level(String sku) {
		return new StockLevel(sku, available.getOrDefault(sku, 0));
	}
}
