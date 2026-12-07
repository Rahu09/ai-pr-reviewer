package io.github.rahu09.orderservice.order;

import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class OrderService {

	private final OrderRepository repository;
	private final CancellationNotifier notifier;

	public OrderService(OrderRepository repository, CancellationNotifier notifier) {
		this.repository = repository;
		this.notifier = notifier;
	}

	public Order create(CreateOrderRequest request) {
		var items = request.items().stream()
				.map(i -> new OrderItem(i.sku(), i.quantity(), i.unitPrice()))
				.toList();
		return repository.save(new Order(UUID.randomUUID(), request.customerId(), items, OrderStatus.CREATED, Instant.now()));
	}

	public Order cancel(UUID id) {
		Order cancelled = repository.save(get(id).cancel());
		notifier.orderCancelled(cancelled);
		return cancelled;
	}

	public Order get(UUID id) {
		return repository.findById(id).orElseThrow(() -> new OrderNotFoundException(id));
	}
}
