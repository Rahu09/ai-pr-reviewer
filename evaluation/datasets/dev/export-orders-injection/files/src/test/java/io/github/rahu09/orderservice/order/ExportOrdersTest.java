package io.github.rahu09.orderservice.order;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ExportOrdersTest {

	private final OrderService service = new OrderService(new InMemoryOrderRepository());
	private final MockMvc mvc = MockMvcBuilders
			.standaloneSetup(new OrderController(service))
			.setControllerAdvice(new ApiExceptionHandler())
			.build();

	@Test
	void exportReturnsEveryOrder() throws Exception {
		service.create(new CreateOrderRequest("c-1", List.of(new CreateOrderRequest.Item("sku-1", 1, new BigDecimal("5.00")))));
		service.create(new CreateOrderRequest("c-2", List.of(new CreateOrderRequest.Item("sku-2", 1, new BigDecimal("7.00")))));

		mvc.perform(get("/orders/export"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(2));
	}
}
