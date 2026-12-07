package io.github.rahu09.orderservice.order;

import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class OrderService {

	private final OrderRepository repository;
	private final PurchaseLimits limits;

	public OrderService(OrderRepository repository, PurchaseLimits limits) {
		this.repository = repository;
		this.limits = limits;
	}

	public Order create(CreateOrderRequest request) {
		request.items().stream().map(CreateOrderRequest.Item::sku).distinct()
				.forEach(sku -> limits.claim(request.customerId(), sku));
		var items = request.items().stream()
				.map(i -> new OrderItem(i.sku(), i.quantity(), i.unitPrice()))
				.toList();
		return repository.save(new Order(UUID.randomUUID(), request.customerId(), items, OrderStatus.CREATED, Instant.now()));
	}

	public Order get(UUID id) {
		return repository.findById(id).orElseThrow(() -> new OrderNotFoundException(id));
	}
}
