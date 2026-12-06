package io.github.rahu09.orderservice.order;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ShipOrderTest {

	private final InMemoryOrderRepository repository = new InMemoryOrderRepository();
	private final MockMvc mvc = MockMvcBuilders
			.standaloneSetup(new OrderController(new OrderService(repository)))
			.setControllerAdvice(new ApiExceptionHandler())
			.build();

	@Test
	void shipsAPaidOrder() throws Exception {
		Order paid = repository.save(new Order(UUID.randomUUID(), "c-1",
				List.of(new OrderItem("sku-1", 1, new BigDecimal("5.00"))), OrderStatus.PAID, Instant.now()));

		mvc.perform(post("/orders/" + paid.id() + "/ship"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("SHIPPED"));
	}
}
