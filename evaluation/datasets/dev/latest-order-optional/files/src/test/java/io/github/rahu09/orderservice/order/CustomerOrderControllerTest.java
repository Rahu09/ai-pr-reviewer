package io.github.rahu09.orderservice.order;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CustomerOrderControllerTest {

	private final OrderService service = new OrderService(new InMemoryOrderRepository());
	private final MockMvc mvc = MockMvcBuilders
			.standaloneSetup(new CustomerOrderController(service))
			.setControllerAdvice(new ApiExceptionHandler())
			.build();

	@Test
	void latestReturnsTheOrderOfThatCustomer() throws Exception {
		service.create(new CreateOrderRequest("c-2", List.of(new CreateOrderRequest.Item("sku-1", 1, new BigDecimal("5.00")))));
		Order newest = service.create(new CreateOrderRequest("c-1", List.of(new CreateOrderRequest.Item("sku-2", 2, new BigDecimal("3.00")))));

		mvc.perform(get("/customers/c-1/orders/latest"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.id").value(newest.id().toString()))
				.andExpect(jsonPath("$.total").value(6.00));
	}

	@Test
	void customerWithoutOrdersReturns404() throws Exception {
		mvc.perform(get("/customers/c-unknown/orders/latest"))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.detail").value("Customer c-unknown has no orders"));
	}
}
