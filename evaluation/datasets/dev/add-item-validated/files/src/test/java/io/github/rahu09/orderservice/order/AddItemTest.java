package io.github.rahu09.orderservice.order;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AddItemTest {

	private final InMemoryOrderRepository repository = new InMemoryOrderRepository();
	private final OrderService service = new OrderService(repository);
	private final MockMvc mvc = MockMvcBuilders
			.standaloneSetup(new OrderController(service))
			.setControllerAdvice(new ApiExceptionHandler())
			.build();

	private CreateOrderRequest request() {
		return new CreateOrderRequest("c-1", List.of(new CreateOrderRequest.Item("sku-1", 2, new BigDecimal("5.00"))));
	}

	@Test
	void addsAnItemToACreatedOrder() throws Exception {
		Order order = service.create(request());

		mvc.perform(post("/orders/" + order.id() + "/items").contentType(MediaType.APPLICATION_JSON).content("""
				{"sku":"sku-2","quantity":1,"unitPrice":3.00}
				"""))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items.length()").value(2));
	}

	@Test
	void negativeUnitPriceReturns400() throws Exception {
		Order order = service.create(request());

		mvc.perform(post("/orders/" + order.id() + "/items").contentType(MediaType.APPLICATION_JSON).content("""
				{"sku":"sku-2","quantity":1,"unitPrice":-50.00}
				"""))
				.andExpect(status().isBadRequest());
	}

	@Test
	void addingToACancelledOrderReturns409() throws Exception {
		Order order = service.create(request());
		repository.save(order.cancel());

		mvc.perform(post("/orders/" + order.id() + "/items").contentType(MediaType.APPLICATION_JSON).content("""
				{"sku":"sku-2","quantity":1,"unitPrice":3.00}
				"""))
				.andExpect(status().isConflict());
	}
}
