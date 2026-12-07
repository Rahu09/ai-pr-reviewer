package io.github.rahu09.orderservice.order;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Reads payment states from the payment service. */
@Component
public class PaymentStatusClient {

	private final RestClient client;

	@Autowired
	public PaymentStatusClient(@Value("${orders.payments.base-url}") String baseUrl,
			@Value("${orders.http.connect-timeout:1s}") Duration connectTimeout,
			@Value("${orders.http.read-timeout:2s}") Duration readTimeout) {
		this(RestClient.builder().baseUrl(baseUrl).requestFactory(withTimeouts(connectTimeout, readTimeout)));
	}

	private static JdkClientHttpRequestFactory withTimeouts(Duration connectTimeout, Duration readTimeout) {
		var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(connectTimeout).build());
		factory.setReadTimeout(readTimeout);
		return factory;
	}

	PaymentStatusClient(RestClient.Builder builder) {
		this.client = builder.build();
	}

	public PaymentStatus statusOf(UUID orderId) {
		return client.get().uri("/payments/{orderId}", orderId).retrieve().body(PaymentStatus.class);
	}
}
