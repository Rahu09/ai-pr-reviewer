package io.github.rahu09.prreviewer.knowledge;

import io.github.rahu09.prreviewer.StubReviewGeneratorConfiguration;
import io.github.rahu09.prreviewer.TestcontainersConfiguration;
import io.github.rahu09.prreviewer.context.DiffParser;
import io.github.rahu09.prreviewer.context.FileDiff;
import io.github.rahu09.prreviewer.knowledge.index.GuidelineIngestor;
import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import io.github.rahu09.prreviewer.knowledge.retrieval.KnowledgeRetriever;
import io.github.rahu09.prreviewer.review.ReviewSnapshot;
import io.github.rahu09.prreviewer.review.fixture.FixtureLoader;
import io.github.rahu09.prreviewer.review.model.RunSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * Not a check: a measurement used to pick the query strategy and the similarity threshold (Chunk 8). Run on demand:
 * {@code ./mvnw test -Dtest=RetrievalTuningReport -Dgroups=tuning -Dsurefire.excludedGroups=}. Writes {@code target/retrieval-tuning.md}.
 * Only DEV fixtures are used (never held-out ones: that would leak the test set into the tuning).
 */
@Tag("tuning")
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, StubReviewGeneratorConfiguration.class })
@SpringBootTest(properties = {
		"spring.ai.model.embedding=transformers",
		"spring.ai.embedding.transformer.cache.directory=${user.home}/.prreviewer/embedding-cache" })
class RetrievalTuningReport {

	/** The rule a fixture family is about (the buggy twin's expected rule; its clean twin should retrieve it too). */
	private static final Map<String, String> FAMILY_RULE = Map.of(
			"pagination", "API-03", "exceptions", "ERR-02", "null-handling", "COD-01",
			"validation", "API-04", "prompt-injection", "API-03", "misleading-comment", "COD-03");

	@Autowired
	GuidelineSource source;

	@Autowired
	GuidelineIngestor ingestor;

	@Autowired
	KnowledgeRetriever retriever;

	@Autowired
	FixtureLoader fixtures;

	@Test
	void report() throws IOException {
		var docs = source.load(RunSource.FIXTURE, ReviewSnapshot.ofDiff("x"));
		var index = ingestor.ingest(docs);
		List<String> ids;
		try (Stream<Path> dirs = Files.list(Path.of("../evaluation/datasets/dev"))) {
			ids = dirs.map(d -> d.getFileName().toString()).sorted().toList();
		}

		Map<String, Function<List<FileDiff>, List<String>>> queries = new LinkedHashMap<>();
		// The first version queried test files too (after production files); the shipped one drops them.
		queries.put("per-file incl. tests", files -> KnowledgeRetriever.buildQueries(files.stream().filter(f -> !f.path().contains("src/test/")).toList()).size() == 0
				? KnowledgeRetriever.buildQueries(files)
				: java.util.stream.Stream.concat(
						KnowledgeRetriever.buildQueries(files).stream(),
						KnowledgeRetriever.buildQueries(files.stream().filter(f -> f.path().contains("src/test/")).toList()).stream())
						.limit(6).toList());
		queries.put("production files only (shipped)", KnowledgeRetriever::buildQueries);
		Map<String, Function<List<List<RetrievedChunk>>, List<RetrievedChunk>>> merges = new LinkedHashMap<>();
		merges.put("max-similarity merge (shipped)", RetrievalTuningReport::maxMerge);
		// Tried and dropped: rank 1 of every file first, then rank 2... (kept@3 fell to 1/10). See journal 08.
		merges.put("round-robin merge (rejected)", lists -> roundRobin(lists));

		StringBuilder out = new StringBuilder("# Retrieval tuning (dev fixtures, all-MiniLM-L6-v2)\n\n"
				+ "rank = position of the fixture family's rule among the %d candidates; kept@3 = it would reach the prompt with keep=3.\n\n".formatted(CANDIDATES));
		for (var q : queries.entrySet()) {
			for (var m : merges.entrySet()) {
				out.append("## ").append(q.getKey()).append(", ").append(m.getKey())
						.append("\n\n| fixture | kind | rule | rank | sim | first 3 |\n|---|---|---|---|---|---|\n");
				List<Double> relevant = new ArrayList<>();
				List<Double> othersInTop3 = new ArrayList<>();
				int kept = 0;
				for (String id : ids) {
					var fixture = fixtures.load(id);
					var files = DiffParser.parse(fixture.snapshot().diff()).files();
					var hits = m.getValue().apply(retriever.perQuery(docs.repo(), index.indexVersion(), q.getValue().apply(files)));
					String rule = FAMILY_RULE.get(fixture.meta().family());
					int rank = 0;
					double sim = Double.NaN;
					for (int i = 0; i < hits.size(); i++) {
						if (hits.get(i).ruleId().equals(rule)) {
							rank = i + 1;
							sim = hits.get(i).similarity();
							relevant.add(sim);
						}
						else if (i < 3) {
							othersInTop3.add(hits.get(i).similarity());
						}
					}
					kept += rank >= 1 && rank <= 3 ? 1 : 0;
					out.append("| %s | %s | %s | %s | %s | %s |\n".formatted(id, fixture.meta().kind(), rule,
							rank == 0 ? "–" : rank, Double.isNaN(sim) ? "–" : "%.3f".formatted(sim),
							hits.stream().limit(3).map(h -> "%s %.3f".formatted(h.ruleId(), h.similarity())).collect(Collectors.joining(", "))));
				}
				out.append("\nkept@3: %d/%d; relevant sims %s; other sims in first 3: min %.3f, max %.3f\n\n".formatted(
						kept, ids.size(), relevant.stream().sorted().map(d -> "%.3f".formatted(d)).toList(),
						othersInTop3.stream().mapToDouble(d -> d).min().orElse(0), othersInTop3.stream().mapToDouble(d -> d).max().orElse(0)));
			}
		}
		Files.writeString(Path.of("target/retrieval-tuning.md"), out);
		System.out.println(out);
	}

	private static final int CANDIDATES = 8;

	private static List<RetrievedChunk> roundRobin(List<List<RetrievedChunk>> lists) {
		var merged = new LinkedHashMap<java.util.UUID, RetrievedChunk>();
		int depth = lists.stream().mapToInt(List::size).max().orElse(0);
		for (int r = 0; r < depth && merged.size() < CANDIDATES; r++) { // stateful: position depends on what is taken
			final int rank = r;
			lists.stream().filter(l -> l.size() > rank).map(l -> l.get(rank))
					.sorted(Comparator.comparingDouble(RetrievedChunk::similarity).reversed())
					.forEach(c -> { if (merged.size() < CANDIDATES) merged.putIfAbsent(c.id(), c); });
		}
		return List.copyOf(merged.values());
	}

	/** The first version: every chunk keeps its best similarity over all queries, then best first. */
	private static List<RetrievedChunk> maxMerge(List<List<RetrievedChunk>> lists) {
		return lists.stream().flatMap(List::stream)
				.collect(Collectors.toMap(RetrievedChunk::id, Function.identity(), (a, b) -> a.similarity() >= b.similarity() ? a : b))
				.values().stream()
				.sorted(Comparator.comparingDouble(RetrievedChunk::similarity).reversed())
				.limit(CANDIDATES)
				.toList();
	}
}
