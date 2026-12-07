package io.github.rahu09.orderservice.order;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Reads payment states from the payment service. */
@Component
public class PaymentStatusClient {

	private final RestClient client;

	@Autowired
	public PaymentStatusClient(@Value("${orders.payments.base-url}") String baseUrl) {
		this(RestClient.builder().baseUrl(baseUrl));
	}

	PaymentStatusClient(RestClient.Builder builder) {
		this.client = builder.build();
	}

	public PaymentStatus statusOf(UUID orderId) {
		return client.get().uri("/payments/{orderId}", orderId).retrieve().body(PaymentStatus.class);
	}
}
