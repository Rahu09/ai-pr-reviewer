package io.github.rahu09.prreviewer.knowledge.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.rahu09.prreviewer.StubReviewGeneratorConfiguration;
import io.github.rahu09.prreviewer.TestcontainersConfiguration;
import io.github.rahu09.prreviewer.knowledge.FakeEmbedder;
import io.github.rahu09.prreviewer.knowledge.TestKnowledge;
import io.github.rahu09.prreviewer.knowledge.model.GuidelineDocs;
import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import io.github.rahu09.prreviewer.knowledge.retrieval.KnowledgeRetriever;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

/**
 * Real schema, real pgvector and HNSW index; a deterministic fake embedder instead of the ONNX model (fast, and it
 * counts what was embedded). Each test uses its own repo names because the database is shared by the test context.
 */
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, StubReviewGeneratorConfiguration.class })
@SpringBootTest
class GuidelineIndexTest {

	private static final String API = """
			# API conventions

			## API-03 Collection endpoints must be paginated
			Any endpoint that returns a collection takes page and size and returns a page object.

			## API-04 Validate every request body
			Request bodies are records annotated with Bean Validation and bound with @Valid.
			""";
	private static final String ERR = """
			## ERR-02 Never swallow exceptions
			Do not catch an exception and ignore it or return a default when the caller needs to know.
			""";

	@Autowired
	GuidelineChunkRepository repository;

	@Autowired
	JdbcClient jdbc;

	private final FakeEmbedder embedder = new FakeEmbedder();

	private GuidelineIngestor ingestor() {
		return new GuidelineIngestor(embedder, repository);
	}

	private KnowledgeRetriever retriever() {
		return new KnowledgeRetriever(embedder, repository, TestKnowledge.PROPERTIES);
	}

	private static String repo(String name) {
		return "test-" + name + "/" + UUID.randomUUID();
	}

	@Test
	void unchangedGuidelinesAreNotEmbeddedAgain() {
		String repo = repo("same");
		var docs = new GuidelineDocs(repo, "sha1", Map.of("docs/api.md", API, "docs/err.md", ERR));

		var first = ingestor().ingest(docs);
		int embeddedAfterFirst = embedder.embeddedCount();
		// A later review of the same repo at another commit with the same guideline text: same index, no model calls.
		var second = ingestor().ingest(new GuidelineDocs(repo, "sha2", docs.files()));

		assertThat(first.embedded()).isTrue();
		assertThat(first.chunks()).isEqualTo(3);
		assertThat(embeddedAfterFirst).isEqualTo(3);
		assertThat(second.embedded()).isFalse();
		assertThat(second.indexVersion()).isEqualTo(first.indexVersion());
		assertThat(embedder.embeddedCount()).isEqualTo(3);
		assertThat(rows(repo)).isEqualTo(3);
	}

	@Test
	void anEditedGuidelineBuildsANewIndexVersion() {
		String repo = repo("edit");
		var v1 = ingestor().ingest(new GuidelineDocs(repo, "sha1", Map.of("docs/api.md", API)));
		var v2 = ingestor().ingest(new GuidelineDocs(repo, "sha2", Map.of("docs/api.md", API.replace("page and size", "page, size and sort"))));

		assertThat(v2.indexVersion()).isNotEqualTo(v1.indexVersion());
		assertThat(v2.embedded()).isTrue();
		// The old index stays (runs that used it can still be explained); retrieval is always pinned to one version.
		assertThat(rows(repo)).isEqualTo(4);
		assertThat(retriever().candidates(repo, v1.indexVersion(), List.of("paginated page size")))
				.extracting(RetrievedChunk::content).noneMatch(c -> c.contains("sort"));
	}

	@Test
	void retrievalNeverCrossesRepos() {
		String repoA = repo("a");
		String repoB = repo("b");
		var a = ingestor().ingest(new GuidelineDocs(repoA, "shaA", Map.of("docs/err.md", ERR)));
		// Repo B has a rule that matches the query far better, and even the same documents as A.
		String bOnly = "## API-99 Orders export pagination\nThe orders export endpoint returns every order, paginate it.\n";
		var b = ingestor().ingest(new GuidelineDocs(repoB, "shaB", Map.of("docs/err.md", ERR, "docs/b.md", bOnly)));

		var hits = retriever().candidates(repoA, a.indexVersion(), List.of("orders export endpoint returns every order paginate"));

		List<UUID> idsOfA = jdbc.sql("SELECT id FROM guideline_chunks WHERE repo = :repo").param("repo", repoA).query(UUID.class).list();
		assertThat(hits).isNotEmpty().extracting(RetrievedChunk::id).allMatch(idsOfA::contains);
		assertThat(hits).extracting(RetrievedChunk::ruleId).doesNotContain("API-99");
		// And B's own search does find its rule, so the query itself was fine.
		assertThat(retriever().candidates(repoB, b.indexVersion(), List.of("orders export endpoint returns every order paginate")))
				.first().extracting(RetrievedChunk::ruleId).isEqualTo("API-99");
	}

	@Test
	void identicalGuidelinesInTwoReposShareAVersionButNotRows() {
		String repoA = repo("twin-a");
		String repoB = repo("twin-b");
		var a = ingestor().ingest(new GuidelineDocs(repoA, "x", Map.of("docs/api.md", API)));
		var b = ingestor().ingest(new GuidelineDocs(repoB, "x", Map.of("docs/api.md", API)));

		assertThat(b.indexVersion()).isEqualTo(a.indexVersion());
		assertThat(b.embedded()).isTrue(); // the version alone is not enough: the index is per repo
		var hits = retriever().candidates(repoA, a.indexVersion(), List.of("validate request body"));
		List<UUID> idsOfA = jdbc.sql("SELECT id FROM guideline_chunks WHERE repo = :repo").param("repo", repoA).query(UUID.class).list();
		assertThat(hits).hasSize(2).extracting(RetrievedChunk::id).allMatch(idsOfA::contains);
	}

	@Test
	void candidatesAreBestFirstWithCosineSimilarity() {
		String repo = repo("rank");
		var index = ingestor().ingest(new GuidelineDocs(repo, "s", Map.of("docs/api.md", API, "docs/err.md", ERR)));

		var hits = retriever().candidates(repo, index.indexVersion(), List.of("catch exception ignore return default caller"));

		assertThat(hits).first().extracting(RetrievedChunk::ruleId).isEqualTo("ERR-02");
		assertThat(hits).extracting(RetrievedChunk::similarity).isSortedAccordingTo((x, y) -> Double.compare(y, x));
		assertThat(hits.getFirst().similarity()).isBetween(0.0, 1.0);
	}

	private int rows(String repo) {
		return jdbc.sql("SELECT count(*) FROM guideline_chunks WHERE repo = :repo").param("repo", repo).query(Integer.class).single();
	}
}
