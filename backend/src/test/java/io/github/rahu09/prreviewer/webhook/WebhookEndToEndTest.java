package io.github.rahu09.prreviewer.webhook;

import static io.github.rahu09.prreviewer.webhook.WebhookTestData.SECRET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.rahu09.prreviewer.StubReviewGeneratorConfiguration;
import io.github.rahu09.prreviewer.TestcontainersConfiguration;
import io.github.rahu09.prreviewer.review.ReviewSettings;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * Real Spring wiring and the real schema: signature gate, dedupe on the primary key, the review request stored in the
 * delivery's transaction, and the (temporary) in-process review started only after commit.
 */
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, StubReviewGeneratorConfiguration.class })
@TestPropertySource(properties = "reviewer.webhook.secret=" + SECRET)
@SpringBootTest
class WebhookEndToEndTest {

	@Autowired
	WebApplicationContext context;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	ReviewSettings settings;

	@MockitoBean
	InProcessReviewStarter starter;   // the real one would call GitHub and an LLM

	private MockMvc mvc;

	/** Queue tests get their own PR numbers, so rows left by other tests never match. */
	private static final AtomicInteger NEXT_PR = new AtomicInteger(1000 + (int) (System.nanoTime() % 100_000) * 10);

	@BeforeEach
	void setUp() {
		mvc = MockMvcBuilders.webAppContextSetup(context).build();
	}

	private static MockHttpServletRequestBuilder delivery(String id, String json, String signature) {
		return post("/webhooks/github").contentType(MediaType.APPLICATION_JSON).content(json.getBytes(StandardCharsets.UTF_8))
				.header("X-Hub-Signature-256", signature)
				.header("X-GitHub-Event", "pull_request")
				.header("X-GitHub-Delivery", id);
	}

	private static MockHttpServletRequestBuilder signedDelivery(String id, String json) {
		return delivery(id, json, WebhookTestData.sign(SECRET, json.getBytes(StandardCharsets.UTF_8)));
	}

	private long rows(String id) {
		return jdbc.sql("SELECT count(*) FROM webhook_deliveries WHERE delivery_id = :id").param("id", id).query(Long.class).single();
	}

	@Test
	void aRedeliveryCreatesNoSecondRecordAndNoSecondReview() throws Exception {
		String id = UUID.randomUUID().toString();
		String json = WebhookTestData.trustedOpened();

		mvc.perform(signedDelivery(id, json)).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("ACCEPTED"));
		mvc.perform(signedDelivery(id, json)).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("DUPLICATE"));

		assertThat(rows(id)).isEqualTo(1);
		assertThat(jdbc.sql("SELECT outcome FROM webhook_deliveries WHERE delivery_id = :id").param("id", id).query(String.class).single()).isEqualTo("ACCEPTED");
		// The review was requested exactly once, and only after the row was committed (AFTER_COMMIT listener).
		verify(starter, times(1)).onReviewRequested(new ReviewStartRequested("Rahu09", "order-service-demo", 1, "headsha1", id));
	}

	@Test
	void aBadSignatureIs401AndStoresNothing() throws Exception {
		String id = UUID.randomUUID().toString();

		mvc.perform(delivery(id, WebhookTestData.trustedOpened(), "sha256=" + "00".repeat(32))).andExpect(status().isUnauthorized());

		assertThat(rows(id)).isZero();
		verify(starter, never()).onReviewRequested(any());
	}

	@Test
	void aForkPullRequestIsStoredAsUntrustedAndStartsNothing() throws Exception {
		String id = UUID.randomUUID().toString();
		String json = WebhookTestData.pullRequestEvent("opened", false, "Rahu09", "stranger/order-service-demo", WebhookTestData.REPO);

		mvc.perform(signedDelivery(id, json)).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("IGNORED_UNTRUSTED"));

		assertThat(jdbc.sql("SELECT outcome FROM webhook_deliveries WHERE delivery_id = :id").param("id", id).query(String.class).single()).isEqualTo("IGNORED_UNTRUSTED");
		verify(starter, never()).onReviewRequested(any());
	}

	// --- intake into the queue (Chunk 12) ------------------------------------------------------------------------------

	private List<String> requestStates(int pr) {
		return jdbc.sql("SELECT head_sha || ':' || status || ':' || attempts FROM review_requests WHERE pr_number = :pr ORDER BY created_at, head_sha")
				.param("pr", pr).query(String.class).list();
	}

	@Test
	void openingAPrQueuesOneRequestAndARedeliveryQueuesNoSecond() throws Exception {
		int pr = NEXT_PR.incrementAndGet();
		String id = UUID.randomUUID().toString();
		String json = WebhookTestData.trusted("opened", pr, "c1");

		mvc.perform(signedDelivery(id, json)).andExpect(jsonPath("$.outcome").value("ACCEPTED"));
		mvc.perform(signedDelivery(id, json)).andExpect(jsonPath("$.outcome").value("DUPLICATE"));

		assertThat(requestStates(pr)).containsExactly("c1:QUEUED:0");
		assertThat(jdbc.sql("SELECT config_version FROM review_requests WHERE pr_number = :pr").param("pr", pr).query(String.class).single())
				.isEqualTo(settings.configVersion());
	}

	@Test
	void aSecondPushSupersedesTheQueuedRequestOfTheOlderCommit() throws Exception {
		int pr = NEXT_PR.incrementAndGet();

		mvc.perform(signedDelivery(UUID.randomUUID().toString(), WebhookTestData.trusted("opened", pr, "c1"))).andExpect(status().isOk());
		mvc.perform(signedDelivery(UUID.randomUUID().toString(), WebhookTestData.trusted("synchronize", pr, "c2"))).andExpect(status().isOk());

		assertThat(requestStates(pr)).containsExactly("c1:SUPERSEDED:0", "c2:QUEUED:0");
	}

	@Test
	void aNewDeliveryRequeuesAFailedCommitButLeavesASucceededOneAlone() throws Exception {
		int failedPr = NEXT_PR.incrementAndGet();
		int succeededPr = NEXT_PR.incrementAndGet();
		mvc.perform(signedDelivery(UUID.randomUUID().toString(), WebhookTestData.trusted("opened", failedPr, "c1"))).andExpect(status().isOk());
		mvc.perform(signedDelivery(UUID.randomUUID().toString(), WebhookTestData.trusted("opened", succeededPr, "c1"))).andExpect(status().isOk());
		jdbc.sql("UPDATE review_requests SET status = 'FAILED', attempts = 3, last_error = 'boom' WHERE pr_number = :pr").param("pr", failedPr).update();
		jdbc.sql("UPDATE review_requests SET status = 'SUCCEEDED', attempts = 1 WHERE pr_number = :pr").param("pr", succeededPr).update();

		mvc.perform(signedDelivery(UUID.randomUUID().toString(), WebhookTestData.trusted("reopened", failedPr, "c1"))).andExpect(status().isOk());
		mvc.perform(signedDelivery(UUID.randomUUID().toString(), WebhookTestData.trusted("reopened", succeededPr, "c1"))).andExpect(status().isOk());

		assertThat(requestStates(failedPr)).containsExactly("c1:QUEUED:0");
		assertThat(jdbc.sql("SELECT last_error FROM review_requests WHERE pr_number = :pr").param("pr", failedPr).query(String.class).optional()).isEmpty();
		assertThat(requestStates(succeededPr)).containsExactly("c1:SUCCEEDED:1");
	}

	@Test
	void anIgnoredDeliveryQueuesNothing() throws Exception {
		int pr = NEXT_PR.incrementAndGet();
		String fork = WebhookTestData.pullRequestEvent("opened", false, "Rahu09", "stranger/order-service-demo", WebhookTestData.REPO, pr, "c1");

		mvc.perform(signedDelivery(UUID.randomUUID().toString(), fork)).andExpect(jsonPath("$.outcome").value("IGNORED_UNTRUSTED"));

		assertThat(requestStates(pr)).isEmpty();
	}
}
