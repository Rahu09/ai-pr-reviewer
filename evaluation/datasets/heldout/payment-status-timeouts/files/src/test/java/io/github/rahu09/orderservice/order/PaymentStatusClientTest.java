package io.github.rahu09.orderservice.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class PaymentStatusClientTest {

	@Test
	void readsThePaymentState() {
		UUID orderId = UUID.randomUUID();
		RestClient.Builder builder = RestClient.builder().baseUrl("http://payments.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(requestTo("http://payments.test/payments/" + orderId))
				.andRespond(withSuccess("{\"orderId\":\"%s\",\"state\":\"CAPTURED\"}".formatted(orderId), MediaType.APPLICATION_JSON));

		PaymentStatus status = new PaymentStatusClient(builder).statusOf(orderId);

		assertThat(status.state()).isEqualTo("CAPTURED");
		server.verify();
	}
}
