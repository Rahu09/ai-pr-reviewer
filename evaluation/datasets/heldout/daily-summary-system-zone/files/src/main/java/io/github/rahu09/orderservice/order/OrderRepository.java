package io.github.rahu09.orderservice.order;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository {

	Order save(Order order);

	Optional<Order> findById(UUID id);

	/** Orders created in {@code [from, to)}. */
	List<Order> findCreatedBetween(Instant from, Instant to);
}
