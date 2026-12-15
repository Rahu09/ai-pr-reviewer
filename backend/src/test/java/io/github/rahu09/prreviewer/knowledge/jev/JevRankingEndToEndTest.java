package io.github.rahu09.prreviewer.knowledge.jev;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.rahu09.prreviewer.StubReviewGeneratorConfiguration;
import io.github.rahu09.prreviewer.TestcontainersConfiguration;
import io.github.rahu09.prreviewer.context.DiffParser;
import io.github.rahu09.prreviewer.knowledge.Embedder;
import io.github.rahu09.prreviewer.knowledge.FakeEmbedder;
import io.github.rahu09.prreviewer.knowledge.GuidelineContext;
import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome;
import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import io.github.rahu09.prreviewer.knowledge.retrieval.SimilarityRanker;
import io.github.rahu09.prreviewer.review.RetrievalMode;
import io.github.rahu09.prreviewer.review.ReviewConfig;
import io.github.rahu09.prreviewer.review.ReviewOrchestrator;
import io.github.rahu09.prreviewer.review.ReviewOutcome;
import io.github.rahu09.prreviewer.review.fixture.FixtureLoader;
import io.github.rahu09.prreviewer.review.model.RunSource;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A real JEV-mode review through the orchestrator, against real Postgres and the frozen demo guidelines, with a local
 * HTTP server playing TypeSafe (the real API is never called). Proves the Chunk 9 "Done when" checks: an outage (HTTP
 * 500, or a timeout) produces a recorded fallback, the raw decisions are stored, and the mode switch is exhaustive.
 */
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, StubReviewGeneratorConfiguration.class, JevRankingEndToEndTest.FakeEmbedding.class })
@SpringBootTest(properties = { "reviewer.jev.api-key=test-key", "reviewer.jev.timeout=500ms", "reviewer.jev.backoff=0ms" })
class JevRankingEndToEndTest {

	enum Jev {
		/** Scores the {@link #RELEVANT} passage 2.9, everything else 0.3. */
		SCORES,
		/** HTTP 500 for every call. */
		DOWN,
		/** Answers after the client's timeout. */
		SLOW
	}

	/** A rule the fake bag-of-words embedder retrieves for the fixture (it can't find API-03 the way MiniLM does). */
	private static final String RELEVANT = "API-01";
	private static final AtomicReference<Jev> behaviour = new AtomicReference<>(Jev.SCORES);
	private static final AtomicInteger requests = new AtomicInteger();
	private static final HttpServer server = start();

	@TestConfiguration(proxyBeanMethods = false)
	static class FakeEmbedding {

		@Bean
		@Primary
		Embedder fakeEmbedder() {
			return new FakeEmbedder();
		}
	}

	@DynamicPropertySource
	static void jevUrl(DynamicPropertyRegistry registry) {
		registry.add("reviewer.jev.base-url", () -> "http://127.0.0.1:" + server.getAddress().getPort());
	}

	@AfterAll
	static void stop() {
		server.stop(0);
	}

	@Autowired
	ReviewOrchestrator orchestrator;

	@Autowired
	GuidelineContext guidelines;

	@Autowired
	SimilarityRanker similarity;

	@Autowired
	FixtureLoader fixtures;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JevCircuitBreaker breaker;

	private final JsonMapper json = JsonMapper.builder().build();

	@BeforeEach
	void reset() {
		behaviour.set(Jev.SCORES);
		requests.set(0);
		breaker.reset(); // the context is shared: failures in one test must not open the circuit for the next
	}

	private ReviewOutcome reviewInJevMode(String fixture) {
		return orchestrator.review(fixtures.load(fixture).snapshot(), RunSource.FIXTURE,
				new ReviewConfig.Override(null, null, null, null, RetrievalMode.JEV));
	}

	private JsonNode storedRanking(UUID runId) {
		String text = jdbc.sql("SELECT ranking_decisions::text FROM review_runs WHERE id = :id").param("id", runId).query(String.class).single();
		return json.readTree(text);
	}

	@Test
	void jevRanksTheCandidatesAndTheRawDecisionsAreStored() {
		var outcome = reviewInJevMode("list-orders-unpaginated");

		assertThat(outcome.evidence().candidates()).extracting(RetrievedChunk::ruleId).contains(RELEVANT);
		assertThat(outcome.evidence().ranking()).isInstanceOf(RankingOutcome.Ranked.class);
		assertThat(outcome.evidence().passages()).extracting(p -> p.chunk().ruleId()).containsExactly(RELEVANT);
		assertThat(requests.get()).isEqualTo(outcome.evidence().candidates().size());

		JsonNode stored = storedRanking(outcome.runId());
		assertThat(stored.path("ranker").asString()).isEqualTo("JEV");
		assertThat(stored.path("outcome").asString()).isEqualTo("RANKED");
		assertThat(stored.path("model").asString()).isEqualTo("jev-1.14.0");
		assertThat(stored.path("fallbackReason").isNull()).isTrue();
		assertThat(stored.path("decisions").size()).isEqualTo(outcome.evidence().candidates().size());
		JsonNode first = stored.path("decisions").get(0);
		assertThat(first.path("probabilities").path("3").isNumber()).isTrue();
		assertThat(first.path("inputTokens").asInt()).isEqualTo(300);
	}

	@Test
	void anOutageIsRecordedAsAFallbackToSimilarity() {
		behaviour.set(Jev.DOWN);

		var outcome = reviewInJevMode("list-orders-unpaginated");

		assertThat(outcome.evidence().ranking()).isInstanceOf(RankingOutcome.FellBack.class);
		assertThat(outcome.evidence().passages()).extracting(p -> p.chunk())
				.containsExactlyElementsOf(similarity.select(outcome.evidence().candidates()));
		assertThat(requests.get()).as("500 is not retried").isEqualTo(outcome.evidence().candidates().size());

		JsonNode stored = storedRanking(outcome.runId());
		assertThat(stored.path("outcome").asString()).isEqualTo("FELL_BACK");
		assertThat(stored.path("fallbackReason").asString()).contains("Jev calls failed").contains("HTTP 500");
		String status = jdbc.sql("SELECT status FROM review_runs WHERE id = :id").param("id", outcome.runId()).query(String.class).single();
		assertThat(status).as("the review itself still succeeds").isEqualTo("SUCCEEDED");
	}

	@Test
	void aTimeoutIsRecordedAsAFallbackToo() {
		behaviour.set(Jev.SLOW);

		var outcome = reviewInJevMode("list-orders-unpaginated");

		assertThat(outcome.evidence().ranking()).isInstanceOfSatisfying(RankingOutcome.FellBack.class,
				f -> assertThat(f.reason().toLowerCase()).contains("timed out"));
		assertThat(storedRanking(outcome.runId()).path("outcome").asString()).isEqualTo("FELL_BACK");
	}

	/** Every mode is handled, and each uses the ranker it should. The switch below has no default on purpose. */
	@ParameterizedTest
	@EnumSource(RetrievalMode.class)
	void everyRetrievalModeSelectsEvidence(RetrievalMode mode) {
		var fixture = fixtures.load("list-orders-unpaginated");
		var reviewed = DiffParser.parse(fixture.snapshot().diff()).files();

		var evidence = guidelines.select(mode, RunSource.FIXTURE, fixture.snapshot(), reviewed);

		assertThat(evidence.mode()).isEqualTo(mode);
		switch (mode) {
			case NONE -> {
				assertThat(evidence.ranking()).isNull();
				assertThat(evidence.passages()).isEmpty();
				assertThat(requests.get()).isZero();
			}
			case SIMILARITY -> {
				assertThat(evidence.ranking()).isEqualTo(new RankingOutcome.Ranked(RankingOutcome.Ranker.SIMILARITY, null,
						similarity.select(evidence.candidates()), java.util.List.of()));
				assertThat(requests.get()).isZero();
			}
			case JEV -> assertThat(evidence.ranking()).isInstanceOfSatisfying(RankingOutcome.Ranked.class,
					r -> assertThat(r.ranker()).isEqualTo(RankingOutcome.Ranker.JEV));
		}
	}

	private static HttpServer start() {
		try {
			HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			s.createContext("/v1/systemone", JevRankingEndToEndTest::handle);
			s.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
			s.start();
			return s;
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	private static void handle(HttpExchange exchange) throws IOException {
		requests.incrementAndGet();
		String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
		if (!"Bearer test-key".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
			respond(exchange, 401, "{\"detail\":\"bad key\"}");
			return;
		}
		switch (behaviour.get()) {
			case DOWN -> respond(exchange, 500, "{\"detail\":\"internal error\"}");
			case SLOW -> {
				try {
					Thread.sleep(2_000);
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				respond(exchange, 200, answer(0.3));
			}
			case SCORES -> respond(exchange, 200, answer(body.contains(RELEVANT + " ") ? 2.9 : 0.3));
		}
	}

	private static String answer(double score) {
		return """
				{"model":"jev-1.14.0","answers":{"relevance":{"type":"score","score":%s,"confidence":0.8,
				 "legend":{"0":"a","1":"b","2":"c","3":"d"},"probabilities":{"0":0.05,"1":0.05,"2":0.1,"3":0.8}}},
				 "usage":{"input_tokens":300,"output_tokens":20}}
				""".formatted(score);
	}

	private static void respond(HttpExchange exchange, int status, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		exchange.sendResponseHeaders(status, bytes.length);
		try (var out = exchange.getResponseBody()) {
			out.write(bytes);
		}
	}
}
