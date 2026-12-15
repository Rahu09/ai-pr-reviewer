package io.github.rahu09.prreviewer.webhook;

import static io.github.rahu09.prreviewer.webhook.WebhookTestData.SECRET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import io.github.rahu09.prreviewer.StubReviewGeneratorConfiguration;
import io.github.rahu09.prreviewer.TestcontainersConfiguration;
import io.github.rahu09.prreviewer.review.ReviewSettings;
import jakarta.servlet.ServletException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * Intake is ONE transaction (ADR-0021): when the request insert fails, the delivery row must roll back too, or GitHub's
 * redelivery would be answered DUPLICATE and the review lost. The failure is real: a null config version breaks the
 * NOT NULL constraint in Postgres, after the delivery row was already inserted in the same transaction.
 */
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, StubReviewGeneratorConfiguration.class })
@TestPropertySource(properties = "reviewer.webhook.secret=" + SECRET)
@SpringBootTest
class WebhookIntakeAtomicityTest {

	@Autowired
	WebApplicationContext context;

	@Autowired
	JdbcClient jdbc;

	@MockitoBean
	ReviewSettings settings;

	@MockitoBean
	InProcessReviewStarter starter;

	private long count(String sql, Object id) {
		return jdbc.sql(sql).param("id", id).query(Long.class).single();
	}

	@Test
	void aFailingRequestInsertRollsTheDeliveryBackSoTheRedeliveryIsAccepted() throws Exception {
		MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
		int pr = 900_000 + (int) (System.nanoTime() % 90_000);
		String id = UUID.randomUUID().toString();
		byte[] body = WebhookTestData.trusted("opened", pr, "c1").getBytes(StandardCharsets.UTF_8);
		var delivery = post("/webhooks/github").contentType(MediaType.APPLICATION_JSON).content(body)
				.header("X-Hub-Signature-256", WebhookTestData.sign(SECRET, body))
				.header("X-GitHub-Event", "pull_request")
				.header("X-GitHub-Delivery", id);
		when(settings.configVersion()).thenReturn(null, "0123456789ab");

		// Not mapped by a handler: the servlet container answers 500, and GitHub shows a failed delivery it can redeliver.
		assertThatThrownBy(() -> mvc.perform(delivery))
				.isInstanceOf(ServletException.class)
				.rootCause().hasMessageContaining("null value in column \"config_version\"");

		assertThat(count("SELECT count(*) FROM webhook_deliveries WHERE delivery_id = :id", id)).isZero();
		assertThat(count("SELECT count(*) FROM review_requests WHERE pr_number = :id", pr)).isZero();
		verify(starter, never()).onReviewRequested(any());

		// GitHub's redelivery (same delivery id) now goes through: nothing was half-stored.
		mvc.perform(delivery).andExpect(jsonPath("$.outcome").value("ACCEPTED"));
		assertThat(count("SELECT count(*) FROM webhook_deliveries WHERE delivery_id = :id", id)).isEqualTo(1);
		assertThat(count("SELECT count(*) FROM review_requests WHERE pr_number = :id", pr)).isEqualTo(1);
	}
}
