package io.github.rahu09.orderservice.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderServiceTest {

	private final InMemoryOrderRepository repository = new InMemoryOrderRepository();
	private final OrderService service = new OrderService(repository);

	private static CreateOrderRequest.Item item(String sku) {
		return new CreateOrderRequest.Item(sku, 1, new BigDecimal("5.00"));
	}

	private static CreateOrderRequest twoSkus() {
		return new CreateOrderRequest("c-1", List.of(item("sku-1"), item("sku-2")));
	}

	private CreateOrderRequest request() {
		return new CreateOrderRequest("c-1", List.of(new CreateOrderRequest.Item("sku-1", 2, new BigDecimal("5.00"))));
	}

	@Test
	void createsAndFindsAnOrder() {
		Order created = service.create(request());

		assertThat(service.get(created.id())).isEqualTo(created);
		assertThat(created.status()).isEqualTo(OrderStatus.CREATED);
		assertThat(created.total()).isEqualByComparingTo("10.00");
	}

	@Test
	void removesTheLinesOfASku() {
		Order created = service.create(twoSkus());

		Order changed = service.removeItem(created.id(), "sku-1");

		assertThat(changed.items()).extracting(OrderItem::sku).containsExactly("sku-2");
	}

	@Test
	void aPaidOrderCannotChange() {
		Order created = service.create(twoSkus());
		Order paid = new Order(created.id(), created.customerId(), created.items(), OrderStatus.PAID, created.createdAt());
		repository.save(paid);

		assertThatThrownBy(() -> service.removeItem(created.id(), "sku-1")).isInstanceOf(OrderStateException.class);
	}

	@Test
	void removesALineInTheMiddleOfALongOrder() {
		var items = List.of(item("sku-1"), item("sku-2"), item("sku-3"), item("sku-4"));
		Order created = service.create(new CreateOrderRequest("c-1", items));

		assertThat(service.removeItem(created.id(), "sku-2").items()).extracting(OrderItem::sku).containsExactly("sku-1", "sku-3", "sku-4");
	}

	@Test
	void unknownOrderIsNotFound() {
		assertThatThrownBy(() -> service.get(UUID.randomUUID())).isInstanceOf(OrderNotFoundException.class);
	}
}
