package io.github.rahu09.orderservice.order;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class OrderService {

	private final OrderRepository repository;

	public OrderService(OrderRepository repository) {
		this.repository = repository;
	}

	public Order create(CreateOrderRequest request) {
		var items = mergeDuplicateLines(request.items());
		return repository.save(new Order(UUID.randomUUID(), request.customerId(), items, OrderStatus.CREATED, Instant.now()));
	}

	/** Clients sometimes send the same SKU twice (two clicks on "add"); lines with the same SKU and price are merged. */
	private static List<OrderItem> mergeDuplicateLines(List<CreateOrderRequest.Item> requested) {
		Map<LineKey, OrderItem> lines = new LinkedHashMap<>();
		for (var item : requested) {
			lines.merge(new LineKey(item.sku(), item.unitPrice()), new OrderItem(item.sku(), item.quantity(), item.unitPrice()),
					(first, again) -> new OrderItem(first.sku(), first.quantity() + again.quantity(), first.unitPrice()));
		}
		return List.copyOf(lines.values());
	}

	public Order get(UUID id) {
		return repository.findById(id).orElseThrow(() -> new OrderNotFoundException(id));
	}
}
