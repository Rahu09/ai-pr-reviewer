package io.github.rahu09.prreviewer.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.rahu09.prreviewer.StubReviewGeneratorConfiguration;
import io.github.rahu09.prreviewer.TestcontainersConfiguration;
import io.github.rahu09.prreviewer.context.DiffParser;
import io.github.rahu09.prreviewer.knowledge.index.GuidelineIngestor;
import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import io.github.rahu09.prreviewer.knowledge.retrieval.KnowledgeRetriever;
import io.github.rahu09.prreviewer.review.RetrievalMode;
import io.github.rahu09.prreviewer.review.ReviewConfig;
import io.github.rahu09.prreviewer.review.ReviewOrchestrator;
import io.github.rahu09.prreviewer.review.ReviewSnapshot;
import io.github.rahu09.prreviewer.review.fixture.FixtureLoader;
import io.github.rahu09.prreviewer.review.model.RunSource;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

/**
 * The only test that loads the real local embedding model (all-MiniLM-L6-v2 via ONNX). The first run downloads it
 * into the cache directory (pitfalls §7); afterwards it runs offline. No LLM is called: the generator is the stub.
 */
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, StubReviewGeneratorConfiguration.class })
@SpringBootTest(properties = {
		"spring.ai.model.embedding=transformers",
		"spring.ai.embedding.transformer.cache.directory=${user.home}/.prreviewer/embedding-cache" })
class RealEmbeddingRetrievalTest {

	@Autowired
	GuidelineSource source;

	@Autowired
	GuidelineIngestor ingestor;

	@Autowired
	KnowledgeRetriever retriever;

	@Autowired
	ReviewOrchestrator orchestrator;

	@Autowired
	FixtureLoader fixtures;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	Embedder embedder;

	private List<RetrievedChunk> search(String query) {
		var docs = source.load(RunSource.FIXTURE, ReviewSnapshot.ofDiff("x"));
		var index = ingestor.ingest(docs);
		return retriever.candidates(docs.repo(), index.indexVersion(), List.of(query));
	}

	@Test
	void theRealModelIsTheLocalOnnxOne() {
		assertThat(embedder.modelName()).isEqualTo("all-MiniLM-L6-v2");
		assertThat(embedder.embed(List.of("hello")).getFirst()).hasSize(384);
	}

	/** Queries that share almost no words with the rule text: the match has to come from meaning, not keywords. */
	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
			"this endpoint hands back every single record at once, however many there are | API-03",
			"the failure is caught and quietly dropped, so the client believes everything went fine | ERR-02",
			"when nothing matches, the lookup gives back nothing at all instead of an empty optional | COD-01",
			"the javadoc promises a check that the method body never actually performs | COD-03",
			"incoming JSON payload fields are trusted without any constraint annotations | API-04" })
	void aParaphrasedQueryFindsTheRightRule(String query, String expectedRule) {
		var hits = search(query);

		assertThat(hits.stream().limit(3).map(RetrievedChunk::ruleId).toList())
				.as("top 3 for '%s': %s", query, hits.stream().map(h -> "%s %.3f".formatted(h.ruleId(), h.similarity())).toList())
				.contains(expectedRule);
	}

	@Test
	void unchangedGuidelinesAreNotReEmbeddedWithTheRealModelEither() {
		var docs = source.load(RunSource.FIXTURE, ReviewSnapshot.ofDiff("x"));
		var first = ingestor.ingest(docs);
		var again = ingestor.ingest(docs);

		assertThat(again.embedded()).isFalse();
		assertThat(again.indexVersion()).isEqualTo(first.indexVersion());
	}

	@Test
	void aSimilarityDryRunStoresWhatWasRetrievedOnTheRun() {
		var fixture = fixtures.load("list-orders-unpaginated");

		var outcome = orchestrator.review(fixture.snapshot(), RunSource.FIXTURE,
				new ReviewConfig.Override(null, null, null, null, RetrievalMode.SIMILARITY));

		assertThat(outcome.evidence().candidates()).extracting(RetrievedChunk::ruleId).contains("API-03");
		String stored = jdbc.sql("SELECT retrieval::text FROM review_runs WHERE id = :id").param("id", outcome.runId()).query(String.class).single();
		assertThat(stored).contains("\"mode\": \"SIMILARITY\"").contains("API-03").contains(outcome.evidence().indexVersion());
		assertThat(KnowledgeRetriever.buildQueries(DiffParser.parse(fixture.snapshot().diff()).files())).isNotEmpty();
	}
}
