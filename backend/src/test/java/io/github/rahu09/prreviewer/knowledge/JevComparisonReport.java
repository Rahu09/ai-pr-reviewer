package io.github.rahu09.prreviewer.knowledge;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.rahu09.prreviewer.StubReviewGeneratorConfiguration;
import io.github.rahu09.prreviewer.TestcontainersConfiguration;
import io.github.rahu09.prreviewer.context.DiffParser;
import io.github.rahu09.prreviewer.knowledge.index.GuidelineIngestor;
import io.github.rahu09.prreviewer.knowledge.jev.JevProperties;
import io.github.rahu09.prreviewer.knowledge.jev.JevRanker;
import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome;
import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome.Decision;
import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome.FellBack;
import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome.Ranked;
import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import io.github.rahu09.prreviewer.knowledge.retrieval.KnowledgeRetriever;
import io.github.rahu09.prreviewer.knowledge.retrieval.SimilarityRanker;
import io.github.rahu09.prreviewer.review.ReviewSnapshot;
import io.github.rahu09.prreviewer.review.fixture.FixtureLoader;
import io.github.rahu09.prreviewer.review.model.RunSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.json.JsonMapper;

/**
 * Not a check: the Chunk 9 "Done when" measurement, variant B (similarity) vs C (Jev) candidate selection on the DEV
 * fixtures. It calls the REAL TypeSafe API with {@code TYPESAFE_API_KEY} from {@code .env} (80 Score calls: 10
 * fixtures × 8 candidates), so it is tagged and excluded from every normal build and from CI. Run on demand:
 * {@code ./mvnw test -Dtest=JevComparisonReport -Dgroups=tuning -Dsurefire.excludedGroups=}. Skipped without a key.
 * Writes {@code target/jev-comparison.md} and the raw answers to {@code target/jev-comparison.json}.
 */
@Tag("tuning")
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, StubReviewGeneratorConfiguration.class })
@SpringBootTest(properties = {
		"spring.ai.model.embedding=transformers",
		"spring.ai.embedding.transformer.cache.directory=${user.home}/.prreviewer/embedding-cache",
		// The test profile blanks the key and points Jev nowhere; this report is the one deliberate exception.
		"reviewer.jev.api-key=${TYPESAFE_API_KEY:}",
		"reviewer.jev.base-url=https://api.typesafe.ai",
		"reviewer.jev.timeout=15s" })
class JevComparisonReport {

	/** Same answer key as RetrievalTuningReport: the rule a fixture family is about. */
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
	SimilarityRanker similarity;

	@Autowired
	JevRanker jev;

	@Autowired
	JevProperties jevProperties;

	@Autowired
	FixtureLoader fixtures;

	record Row(String fixture, String kind, String rule, int rank, List<String> b, String outcome, List<String> c, List<Decision> decisions, long ms) {
	}

	@Test
	void report() throws IOException {
		assumeTrue(jevProperties.configured(), "TYPESAFE_API_KEY is not set in .env: nothing to measure");
		var docs = source.load(RunSource.FIXTURE, ReviewSnapshot.ofDiff("x"));
		var index = ingestor.ingest(docs);
		List<String> ids;
		try (Stream<Path> dirs = Files.list(Path.of("../evaluation/datasets/dev"))) {
			ids = dirs.map(d -> d.getFileName().toString()).sorted().toList();
		}

		// A plain loop: the fixtures run one after another, so Jev sees at most `concurrency` calls at once.
		List<Row> rows = new java.util.ArrayList<>();
		for (String id : ids) {
			var fixture = fixtures.load(id);
			var files = DiffParser.parse(fixture.snapshot().diff()).files();
			List<RetrievedChunk> candidates = retriever.candidates(docs.repo(), index.indexVersion(), KnowledgeRetriever.buildQueries(files));
			String rule = FAMILY_RULE.get(fixture.meta().family());
			int rank = candidates.stream().map(RetrievedChunk::ruleId).toList().indexOf(rule) + 1;
			long start = System.nanoTime();
			RankingOutcome c = jev.rank(files, candidates);
			long ms = (System.nanoTime() - start) / 1_000_000;
			String outcome = switch (c) {
				case Ranked _ -> "RANKED";
				case FellBack f -> "FELL_BACK: " + f.reason();
			};
			List<Decision> decisions = switch (c) {
				case Ranked r -> r.decisions();
				case FellBack f -> f.decisions();
			};
			rows.add(new Row(id, fixture.meta().kind(), rule, rank, rules(similarity.select(candidates)), outcome, rules(c.kept()), decisions, ms));
		}

		Files.writeString(Path.of("target/jev-comparison.md"), markdown(rows));
		Files.writeString(Path.of("target/jev-comparison.json"), JsonMapper.builder().build().writerWithDefaultPrettyPrinter().writeValueAsString(rows));
		System.out.println(markdown(rows));
	}

	private static List<String> rules(List<RetrievedChunk> chunks) {
		return chunks.stream().map(RetrievedChunk::ruleId).toList();
	}

	private static String markdown(List<Row> rows) {
		StringBuilder out = new StringBuilder("""
				# Variant B (similarity) vs C (Jev) candidate selection, dev fixtures

				Same 8 candidates per fixture for both; B keeps similarity >= 0.20, top 3; C keeps Jev expected level >= 2, top 3.
				rank = the family rule's position among the 8 by similarity ("–" = not retrieved). Jev scores are expected levels (0-3).

				| fixture | kind | rule | rank | B kept | C kept | rule in B | rule in C | Jev score of rule | ms |
				|---|---|---|---|---|---|---|---|---|---|
				""");
		for (Row r : rows) {
			String ruleScore = r.decisions().stream().filter(d -> d.ruleId().equals(r.rule())).findFirst()
					.map(d -> "%.2f (conf %.2f)".formatted(d.score(), d.confidence())).orElse("–");
			out.append("| %s | %s | %s | %s | %s | %s | %s | %s | %s | %d |\n".formatted(r.fixture(), r.kind(), r.rule(), r.rank() == 0 ? "–" : r.rank(),
					String.join(", ", r.b()), r.outcome().equals("RANKED") ? (r.c().isEmpty() ? "(none)" : String.join(", ", r.c())) : r.outcome(),
					r.b().contains(r.rule()) ? "yes" : "no", r.c().contains(r.rule()) ? "yes" : "no", ruleScore, r.ms()));
		}
		long inB = rows.stream().filter(r -> r.b().contains(r.rule())).count();
		long inC = rows.stream().filter(r -> r.c().contains(r.rule())).count();
		long retrieved = rows.stream().filter(r -> r.rank() > 0).count();
		long fellBack = rows.stream().filter(r -> !r.outcome().equals("RANKED")).count();
		double keptB = rows.stream().mapToInt(r -> r.b().size()).average().orElse(0);
		double keptC = rows.stream().mapToInt(r -> r.c().size()).average().orElse(0);
		int tokens = rows.stream().flatMap(r -> r.decisions().stream()).mapToInt(Decision::inputTokens).sum();
		String models = rows.stream().flatMap(r -> r.decisions().stream()).map(Decision::model).distinct().collect(Collectors.joining(", "));
		out.append("""

				Family rule reaches the prompt: **B %d/%d, C %d/%d** (it is among the 8 candidates in %d/%d).
				Passages kept per fixture: B %.1f, C %.1f on average. Fallbacks: %d. Jev input tokens: %d. Model: %s.

				All Jev answers per fixture (rule: expected level):

				""".formatted(inB, rows.size(), inC, rows.size(), retrieved, rows.size(), keptB, keptC, fellBack, tokens, models));
		for (Row r : rows) {
			out.append("- %s: %s\n".formatted(r.fixture(), r.decisions().stream()
					.map(d -> "%s %.2f".formatted(d.ruleId(), d.score())).collect(Collectors.joining(", "))));
		}
		return out.toString();
	}
}
