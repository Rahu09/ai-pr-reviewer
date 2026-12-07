package io.github.rahu09.orderservice.order;

import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class OrderService {

	private static final Logger log = LoggerFactory.getLogger(OrderService.class);

	private final OrderRepository repository;

	public OrderService(OrderRepository repository) {
		this.repository = repository;
	}

	public Order create(CreateOrderRequest request) {
		var items = request.items().stream()
				.map(i -> new OrderItem(i.sku(), i.quantity(), i.unitPrice()))
				.toList();
		Order saved = repository.save(new Order(UUID.randomUUID(), request.customerId(), items, OrderStatus.CREATED, Instant.now()));
		log.info("Created order {} with {} line(s)", saved.id(), saved.items().size());
		return saved;
	}

	public Order get(UUID id) {
		return repository.findById(id).orElseThrow(() -> {
			log.info("Order {} not found", id);
			return new OrderNotFoundException(id);
		});
	}
}
