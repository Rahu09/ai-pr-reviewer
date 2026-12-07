package io.github.rahu09.orderservice.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class OrderService {

	private final OrderRepository repository;

	public OrderService(OrderRepository repository) {
		this.repository = repository;
	}

	public Order create(CreateOrderRequest request) {
		var items = request.items().stream()
				.map(i -> new OrderItem(i.sku(), i.quantity(), i.unitPrice()))
				.toList();
		return repository.save(new Order(UUID.randomUUID(), request.customerId(), items, OrderStatus.CREATED, Instant.now()));
	}

	/** Number of orders and revenue of one business day. */
	public DailySummary dailySummary(LocalDate date) {
		Instant from = date.atStartOfDay(ZoneId.systemDefault()).toInstant();
		Instant to = date.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant();
		var orders = repository.findCreatedBetween(from, to);
		BigDecimal revenue = orders.stream().map(Order::total).reduce(BigDecimal.ZERO, BigDecimal::add);
		return new DailySummary(date, orders.size(), revenue);
	}

	public Order get(UUID id) {
		return repository.findById(id).orElseThrow(() -> new OrderNotFoundException(id));
	}
}
