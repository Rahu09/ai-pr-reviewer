package io.github.rahu09.prreviewer.webhook;

import static io.github.rahu09.prreviewer.webhook.WebhookTestData.SECRET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.rahu09.prreviewer.StubReviewGeneratorConfiguration;
import io.github.rahu09.prreviewer.TestcontainersConfiguration;
import io.github.rahu09.prreviewer.github.FakeGitHub;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** The whole way with the real scheduler switched on: a signed webhook in, a review on the PR out, nobody calls poll(). */
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, StubReviewGeneratorConfiguration.class, WebhookToReviewTest.GitHubConfiguration.class })
@SpringBootTest(properties = { "reviewer.webhook.secret=" + SECRET, "reviewer.queue.worker-enabled=true", "reviewer.queue.poll-interval=100ms",
		"reviewer.github.pat=fake-token", "reviewer.github-app.id=" })
@DirtiesContext // its worker must not keep polling while other tests run
class WebhookToReviewTest {

	@TestConfiguration(proxyBeanMethods = false)
	static class GitHubConfiguration {

		@Bean
		FakeGitHub fakeGitHub() {
			return new FakeGitHub();
		}

		@Bean
		DynamicPropertyRegistrar githubUrl(FakeGitHub github) {
			return registry -> registry.add("reviewer.github.api-url", github::url);
		}
	}

	@Autowired
	WebApplicationContext context;

	@Autowired
	FakeGitHub github;

	@Autowired
	JdbcClient jdbc;

	@Test
	void openingAPullRequestMakesAReviewAppear() throws Exception {
		github.push(7, "c1");
		byte[] body = WebhookTestData.trusted("opened", 7, "c1").getBytes(StandardCharsets.UTF_8);

		MockMvcBuilders.webAppContextSetup(context).build()
				.perform(post("/webhooks/github").contentType(MediaType.APPLICATION_JSON).content(body)
						.header("X-Hub-Signature-256", WebhookTestData.sign(SECRET, body))
						.header("X-GitHub-Event", "pull_request")
						.header("X-GitHub-Delivery", UUID.randomUUID().toString()))
				.andExpect(status().isOk());

		await().atMost(Duration.ofSeconds(20)).until(() -> jdbc.sql("SELECT status FROM review_requests WHERE pr_number = 7")
				.query(String.class).single().equals("SUCCEEDED"));
		assertThat(github.reviewsOn(7)).hasSize(1);
	}
}
