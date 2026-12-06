package io.github.rahu09.prreviewer.knowledge.jev;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** No network: MockRestServiceServer plays TypeSafe. The response bodies follow docs.typesafe.ai/api (2026-12-06). */
class JevClientTest {

	static final String ANSWER = """
			{"model":"jev-1.14.0",
			 "answers":{"relevance":{"type":"score","score":2.62,"confidence":0.71,
			   "legend":{"0":"Unrelated","1":"Same topic","2":"Applicable","3":"Explicit"},
			   "probabilities":{"0":0.01,"1":0.05,"2":0.25,"3":0.69}}},
			 "usage":{"input_tokens":412,"output_tokens":20}}
			""";

	private static final String URL = "https://api.typesafe.ai/v1/systemone";
	private static final JevProperties PROPS = new JevProperties("https://api.typesafe.ai", "secret-test-key", "jev-latest",
			Duration.ofSeconds(5), 4, 2, Duration.ofMillis(500), 2.0, 4000);

	private final RestClient.Builder builder = RestClient.builder();
	private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
	private final List<Duration> sleeps = new ArrayList<>();
	private final JevClient client = new JevClient(builder, PROPS, sleeps::add);

	@Test
	void sendsOneScoreQuestionWithTheRubricAndParsesTheAnswer() {
		server.expect(requestTo(URL))
				.andExpect(method(HttpMethod.POST))
				.andExpect(header("Authorization", "Bearer secret-test-key"))
				.andExpect(jsonPath("$.model").value("jev-latest"))
				.andExpect(jsonPath("$.state.change").value("File: A.java\n+ return repo.findAll();"))
				.andExpect(jsonPath("$.state.passage").value("API-03 Collection endpoints must be paginated"))
				.andExpect(jsonPath("$.questions.relevance.type").value("score"))
				.andExpect(jsonPath("$.questions.relevance.instructions").value(JevClient.INSTRUCTIONS))
				.andExpect(jsonPath("$.questions.relevance.criteria.length()").value(4))
				.andExpect(jsonPath("$.questions.relevance.criteria[3]").value("Contains an explicit rule that directly applies to this change"))
				.andRespond(withSuccess(ANSWER, MediaType.APPLICATION_JSON));

		var score = client.score("File: A.java\n+ return repo.findAll();", "API-03 Collection endpoints must be paginated");

		assertThat(score.model()).isEqualTo("jev-1.14.0");
		assertThat(score.score()).isEqualTo(2.62);
		assertThat(score.confidence()).isEqualTo(0.71);
		assertThat(score.probabilities()).containsEntry("3", 0.69).hasSize(4);
		assertThat(score.inputTokens()).isEqualTo(412);
		server.verify();
	}

	@Test
	void rateLimitIsRetriedWithDoublingBackoff() {
		server.expect(times(2), requestTo(URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
		server.expect(requestTo(URL)).andRespond(withSuccess(ANSWER, MediaType.APPLICATION_JSON));

		assertThat(client.score("c", "p").score()).isEqualTo(2.62);
		assertThat(sleeps).containsExactly(Duration.ofMillis(500), Duration.ofMillis(1000));
		server.verify();
	}

	@Test
	void overloadedGivesUpAfterTwoRetries() {
		server.expect(times(3), requestTo(URL)).andRespond(withStatus(HttpStatusCode.valueOf(529)));

		assertThatThrownBy(() -> client.score("c", "p"))
				.isInstanceOfSatisfying(JevException.class, e -> assertThat(e.status()).isEqualTo(529))
				.hasMessage("Jev returned HTTP 529 after 2 retries");
		server.verify();
	}

	@Test
	void serverErrorIsNotRetriedAndNeverLeaksTheKey() {
		server.expect(times(1), requestTo(URL)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

		assertThatThrownBy(() -> client.score("c", "p"))
				.isInstanceOfSatisfying(JevException.class, e -> assertThat(e.status()).isEqualTo(500))
				.hasMessage("Jev returned HTTP 500")
				.hasMessageNotContaining("secret-test-key");
		assertThat(sleeps).isEmpty();
		server.verify();
	}

	@Test
	void timeoutIsAFailureWithoutRetry() {
		server.expect(times(1), requestTo(URL)).andRespond(withException(new SocketTimeoutException("Read timed out")));

		assertThatThrownBy(() -> client.score("c", "p"))
				.isInstanceOfSatisfying(JevException.class, e -> assertThat(e.status()).isZero())
				.hasMessage("Jev call timed out after 5000 ms");
		server.verify();
	}

	@Test
	void anAnswerWithoutTheRelevanceQuestionIsAFailure() {
		server.expect(requestTo(URL)).andRespond(withSuccess("""
				{"model":"jev-1.14.0","answers":{},"usage":{"input_tokens":1,"output_tokens":1}}
				""", MediaType.APPLICATION_JSON));

		assertThatThrownBy(() -> client.score("c", "p")).isInstanceOf(JevException.class).hasMessageContaining("no 'relevance' score answer");
	}

	@Test
	void propertiesNeverPrintTheKey() {
		assertThat(PROPS.toString()).doesNotContain("secret-test-key").contains("apiKey=***");
		assertThat(new JevProperties("u", "  ", "m", Duration.ofSeconds(1), 1, 0, Duration.ZERO, 2, 10).configured()).isFalse();
	}
}
