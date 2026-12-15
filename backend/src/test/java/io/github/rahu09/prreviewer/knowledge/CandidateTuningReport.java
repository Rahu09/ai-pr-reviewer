package io.github.rahu09.prreviewer.knowledge;

import io.github.rahu09.prreviewer.StubReviewGeneratorConfiguration;
import io.github.rahu09.prreviewer.TestcontainersConfiguration;
import io.github.rahu09.prreviewer.context.DiffLine;
import io.github.rahu09.prreviewer.context.DiffParser;
import io.github.rahu09.prreviewer.context.FileDiff;
import io.github.rahu09.prreviewer.knowledge.index.GuidelineChunkRepository;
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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
 * Not a check: a measurement used to pick the candidate strategy (part C, ADR-0024). Run on demand:
 * {@code ./mvnw test -Dtest=CandidateTuningReport -Dgroups=tuning -Dsurefire.excludedGroups=}. Writes
 * {@code target/candidate-tuning.md}. The choice is made on the DEV buggy fixtures; held-out is reported as a check only.
 * <p>recall@8 = the fixture's expected rule is among the 8 candidates (what Jev ranks); sim@3 = it is in the similarity
 * ranker's top 3 (threshold 0.20) over those candidates; top3 kept = the global top 3 by similarity are still among the
 * candidates (so the similarity fallback is unchanged).
 */
@Tag("tuning")
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, StubReviewGeneratorConfiguration.class })
@SpringBootTest(properties = {
		"spring.ai.model.embedding=transformers",
		"spring.ai.embedding.transformer.cache.directory=${user.home}/.prreviewer/embedding-cache" })
class CandidateTuningReport {

	private static final int K = 8;
	private static final int ALL = 64; // more than the 28 rules: every query ranks the whole index

	@Autowired
	GuidelineSource source;

	@Autowired
	GuidelineIngestor ingestor;

	@Autowired
	Embedder embedder;

	@Autowired
	GuidelineChunkRepository repository;

	@Autowired
	FixtureLoader fixtures;

	@Autowired
	KnowledgeProperties properties;

	/** One full ranking per query, best first. */
	record Ranked(List<List<RetrievedChunk>> perQuery) {
	}

	@Test
	void report() throws IOException {
		var docs = source.load(RunSource.FIXTURE, ReviewSnapshot.ofDiff("x"));
		var index = ingestor.ingest(docs);

		Map<String, Function<List<FileDiff>, List<String>>> queryModes = new LinkedHashMap<>();
		queryModes.put("file", KnowledgeRetriever::buildQueries);
		queryModes.put("hunk", CandidateTuningReport::hunkQueries);

		Map<String, Function<List<List<RetrievedChunk>>, List<RetrievedChunk>>> merges = new LinkedHashMap<>();
		merges.put("max (shipped)", l -> maxMerge(l, K));
		merges.put("max@12", l -> maxMerge(l, 12));
		merges.put("round-robin", CandidateTuningReport::roundRobin);
		merges.put("reserve-1", l -> reserve(l, 1));
		merges.put("reserve-2", l -> reserve(l, 2));
		merges.put("centered", CandidateTuningReport::centered);
		merges.put("rrf", CandidateTuningReport::rrf);

		StringBuilder out = new StringBuilder("# Candidate tuning (all-MiniLM-L6-v2, %d candidates)\n\n".formatted(K));
		StringBuilder summary = new StringBuilder("## Summary\n\n| queries | merge | dev recall@8 | dev sim@3 | held-out recall@8 | held-out sim@3 | top3 kept | avg queries |\n|---|---|---|---|---|---|---|---|\n");
		StringBuilder detail = new StringBuilder();

		Map<String, Map<String, Double>> vectors = new java.util.TreeMap<>();
		Map<String, List<String>> sets = new LinkedHashMap<>();
		for (String set : List.of("dev", "heldout")) {
			try (Stream<Path> dirs = Files.list(Path.of("../evaluation/datasets/" + set))) {
				sets.put(set, dirs.map(d -> d.getFileName().toString()).sorted().toList());
			}
		}

		for (var q : queryModes.entrySet()) {
			// Embed once per query mode; every merge reuses the same rankings.
			Map<String, Ranked> ranked = new HashMap<>();
			Map<String, String> rule = new HashMap<>();
			int queryCount = 0;
			int fixtureCount = 0;
			for (var set : sets.entrySet()) {
				for (String id : set.getValue()) {
					var fixture = fixtures.load(id);
					if (!fixture.meta().kind().equals("buggy")) {
						continue;
					}
					var queries = q.getValue().apply(DiffParser.parse(fixture.snapshot().diff()).files());
					var lists = embedder.embed(queries).stream().map(v -> repository.nearest(docs.repo(), index.indexVersion(), v, ALL)).toList();
					ranked.put(id, new Ranked(lists));
					if (q.getKey().equals("file")) {
						var bestByRule = new java.util.TreeMap<String, Double>();
						lists.stream().flatMap(List::stream).forEach(c -> bestByRule.merge(c.ruleId(), c.similarity(), Math::max));
						vectors.put(id, bestByRule);
					}
					rule.put(id, fixture.meta().expectedRuleIds().getFirst());
					queryCount += queries.size();
					fixtureCount++;
				}
			}
			for (var m : merges.entrySet()) {
				detail.append("## ").append(q.getKey()).append(" queries, ").append(m.getKey())
						.append("\n\n| set | fixture | rule | queries | rank | sim | sim@3 | candidates |\n|---|---|---|---|---|---|---|---|\n");
				Map<String, int[]> score = new HashMap<>(); // set -> {recall, sim3, n}
				int top3Kept = 0;
				for (var set : sets.entrySet()) {
					for (String id : set.getValue()) {
						Ranked r = ranked.get(id);
						if (r == null) {
							continue;
						}
						List<RetrievedChunk> cands = m.getValue().apply(r.perQuery());
						List<RetrievedChunk> global = maxMerge(r.perQuery(), 3);
						top3Kept += cands.stream().map(RetrievedChunk::id).toList().containsAll(global.stream().map(RetrievedChunk::id).toList()) ? 1 : 0;
						String want = rule.get(id);
						int rank = 0;
						for (int i = 0; i < cands.size(); i++) {
							if (cands.get(i).ruleId().equals(want)) {
								rank = i + 1;
							}
						}
						boolean sim3 = cands.stream().filter(c -> c.similarity() >= 0.20)
								.sorted(Comparator.comparingDouble(RetrievedChunk::similarity).reversed()).limit(3)
								.anyMatch(c -> c.ruleId().equals(want));
						int[] s = score.computeIfAbsent(set.getKey(), _ -> new int[3]);
						s[0] += rank > 0 ? 1 : 0;
						s[1] += sim3 ? 1 : 0;
						s[2]++;
						double best = r.perQuery().stream().flatMap(List::stream).filter(c -> c.ruleId().equals(want))
								.mapToDouble(RetrievedChunk::similarity).max().orElse(Double.NaN);
						detail.append("| %s | %s | %s | %d | %s | %.3f | %s | %s |\n".formatted(set.getKey(), id, want, r.perQuery().size(),
								rank == 0 ? "–" : rank, best, sim3 ? "yes" : "no",
								cands.stream().map(RetrievedChunk::ruleId).collect(Collectors.joining(" "))));
					}
				}
				detail.append('\n');
				int[] dev = score.get("dev");
				int[] held = score.get("heldout");
				summary.append("| %s | %s | %d/%d | %d/%d | %d/%d | %d/%d | %d/%d | %.1f |\n".formatted(q.getKey(), m.getKey(),
						dev[0], dev[2], dev[1], dev[2], held[0], held[2], held[1], held[2], top3Kept, dev[2] + held[2],
						(double) queryCount / fixtureCount));
			}
		}
		// The real retriever end to end with keyword-candidates 4 (ADR-0024, rejected; the default is 0).
		var p = properties;
		var withKeywords = new KnowledgeRetriever(embedder, repository, new KnowledgeProperties(p.mode(), p.similarityThreshold(),
				p.candidates(), p.keep(), 4, p.guidelinePaths(), p.fixtureGuidelinesDir()));
		detail.append("## real retriever, vector 8 + keyword 4 (ADR-0024, rejected)\n\n| set | fixture | rule | rank | added by keyword |\n|---|---|---|---|---|\n");
		Map<String, int[]> shipped = new LinkedHashMap<>();
		for (var set : sets.entrySet()) {
			for (String id : set.getValue()) {
				var fixture = fixtures.load(id);
				if (!fixture.meta().kind().equals("buggy")) {
					continue;
				}
				var files = DiffParser.parse(fixture.snapshot().diff()).files();
				var cands = withKeywords.candidates(docs.repo(), index.indexVersion(), KnowledgeRetriever.buildQueries(files), KnowledgeRetriever.keywordText(files));
				String want = fixture.meta().expectedRuleIds().getFirst();
				int rank = cands.stream().map(RetrievedChunk::ruleId).toList().indexOf(want) + 1;
				int[] s = shipped.computeIfAbsent(set.getKey(), _ -> new int[2]);
				s[0] += rank > 0 ? 1 : 0;
				s[1]++;
				detail.append("| %s | %s | %s | %s | %s |\n".formatted(set.getKey(), id, want, rank == 0 ? "–" : rank,
						cands.stream().skip(K).map(c -> "%s %.3f".formatted(c.ruleId(), c.similarity())).collect(Collectors.joining(", "))));
			}
		}
		summary.append("| file | **vector 8 + keyword 4 (real retriever, ADR-0024 rejected)** | %d/%d | – | %d/%d | – | 16/16 | – |\n".formatted(
				shipped.get("dev")[0], shipped.get("dev")[1], shipped.get("heldout")[0], shipped.get("heldout")[1]));
		out.append(summary).append('\n').append(detail);
		Files.writeString(Path.of("target/candidate-vectors.json"), vectors.entrySet().stream()
				.map(e -> "\"%s\": {%s}".formatted(e.getKey(), e.getValue().entrySet().stream()
						.map(r -> "\"%s\": %.4f".formatted(r.getKey(), r.getValue())).collect(Collectors.joining(", "))))
				.collect(Collectors.joining(",\n", "{\n", "\n}\n")));
		Files.writeString(Path.of("target/candidate-tuning.md"), out);
		System.out.println(out);
	}

	/** One query per hunk (file name + the hunk's added lines), production files first; at most 10. */
	static List<String> hunkQueries(List<FileDiff> files) {
		List<FileDiff> production = files.stream().filter(f -> !f.path().contains("src/test/")).toList();
		List<String> out = new ArrayList<>();
		for (FileDiff f : production.isEmpty() ? files : production) { // one diff per hunk; order matters for the cap
			String name = f.path().substring(f.path().lastIndexOf('/') + 1);
			for (var h : f.hunks()) {
				String added = h.lines().stream().filter(DiffLine.Added.class::isInstance).map(l -> l.text().strip())
						.filter(t -> !t.isBlank() && !t.startsWith("import ") && !t.matches("[{}();]*"))
						.collect(Collectors.joining("\n"));
				if (!added.isBlank()) {
					String query = (name + "\n" + added).replaceAll("(?<=[a-z0-9])(?=[A-Z])", " ");
					out.add(query.length() <= 900 ? query : query.substring(0, 900));
				}
			}
		}
		return out.stream().limit(10).toList();
	}

	private static List<RetrievedChunk> byId(Map<UUID, RetrievedChunk> best, List<UUID> order, int k) {
		return order.stream().map(best::get).limit(k).toList();
	}

	private static Map<UUID, RetrievedChunk> bestSim(List<List<RetrievedChunk>> lists) {
		return lists.stream().flatMap(List::stream)
				.collect(Collectors.toMap(RetrievedChunk::id, Function.identity(), (a, b) -> a.similarity() >= b.similarity() ? a : b, LinkedHashMap::new));
	}

	/** Shipped: every chunk keeps its best similarity over the queries; global best first. Each query sees 8. */
	static List<RetrievedChunk> maxMerge(List<List<RetrievedChunk>> lists, int k) {
		return bestSim(lists.stream().map(l -> l.stream().limit(Math.max(k, K)).toList()).toList()).values().stream()
				.sorted(Comparator.comparingDouble(RetrievedChunk::similarity).reversed())
				.limit(k).toList();
	}

	static List<RetrievedChunk> roundRobin(List<List<RetrievedChunk>> lists) {
		var merged = new LinkedHashMap<UUID, RetrievedChunk>();
		for (int r = 0; r < ALL && merged.size() < K; r++) { // stateful: a position depends on what was taken before
			final int rank = r;
			lists.stream().filter(l -> l.size() > rank).map(l -> l.get(rank))
					.sorted(Comparator.comparingDouble(RetrievedChunk::similarity).reversed())
					.forEach(c -> { if (merged.size() < K) merged.putIfAbsent(c.id(), c); });
		}
		return List.copyOf(merged.values());
	}

	/** Each query's top {@code n} are guaranteed a place, then the global best fill the rest. */
	static List<RetrievedChunk> reserve(List<List<RetrievedChunk>> lists, int n) {
		var best = bestSim(lists);
		var picked = new LinkedHashMap<UUID, RetrievedChunk>();
		lists.stream().flatMap(l -> l.stream().limit(n))
				.sorted(Comparator.comparingDouble(RetrievedChunk::similarity).reversed())
				.forEach(c -> { if (picked.size() < K) picked.putIfAbsent(c.id(), best.get(c.id())); });
		best.values().stream().sorted(Comparator.comparingDouble(RetrievedChunk::similarity).reversed())
				.forEach(c -> { if (picked.size() < K) picked.putIfAbsent(c.id(), c); });
		return picked.values().stream().sorted(Comparator.comparingDouble(RetrievedChunk::similarity).reversed()).toList();
	}

	/**
	 * Per-query normalisation: a chunk's score is its similarity minus that query's mean similarity over the index, so
	 * a query that is "close to everything" (a long handler file) can't crowd the others out.
	 */
	static List<RetrievedChunk> centered(List<List<RetrievedChunk>> lists) {
		Map<UUID, Double> score = new HashMap<>();
		var best = bestSim(lists);
		for (var l : lists) {
			double mean = l.stream().mapToDouble(RetrievedChunk::similarity).average().orElse(0);
			l.forEach(c -> score.merge(c.id(), c.similarity() - mean, Math::max));
		}
		List<UUID> order = score.entrySet().stream().sorted(Map.Entry.<UUID, Double>comparingByValue().reversed()).map(Map.Entry::getKey).toList();
		return byId(best, order, K);
	}

	/** Reciprocal rank fusion (k = 60). */
	static List<RetrievedChunk> rrf(List<List<RetrievedChunk>> lists) {
		Map<UUID, Double> score = new HashMap<>();
		var best = bestSim(lists);
		for (var l : lists) {
			for (int i = 0; i < l.size(); i++) {
				score.merge(l.get(i).id(), 1.0 / (60 + i + 1), Double::sum);
			}
		}
		List<UUID> order = score.entrySet().stream().sorted(Map.Entry.<UUID, Double>comparingByValue().reversed()).map(Map.Entry::getKey).toList();
		return byId(best, order, K);
	}
}
