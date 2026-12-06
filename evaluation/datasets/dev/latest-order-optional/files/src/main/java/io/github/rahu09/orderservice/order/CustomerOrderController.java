package io.github.rahu09.orderservice.order;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/customers/{customerId}/orders")
public class CustomerOrderController {

	private final OrderService service;

	public CustomerOrderController(OrderService service) {
		this.service = service;
	}

	@GetMapping("/latest")
	public OrderSummary latest(@PathVariable String customerId) {
		return service.latestFor(customerId);
	}
}
