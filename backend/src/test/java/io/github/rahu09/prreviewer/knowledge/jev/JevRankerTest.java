package io.github.rahu09.prreviewer.knowledge.jev;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.rahu09.prreviewer.context.DiffParser;
import io.github.rahu09.prreviewer.knowledge.TestKnowledge;
import io.github.rahu09.prreviewer.knowledge.model.RankingDecisions;
import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome;
import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome.FellBack;
import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome.Ranked;
import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import io.github.rahu09.prreviewer.knowledge.retrieval.SimilarityRanker;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** The ranking policy of PLAN §7 without HTTP: the scorer is a lambda keyed by the passage's rule ID. */
class JevRankerTest {

	private static final JevProperties PROPS = new JevProperties("https://api.typesafe.ai", "key", "jev-latest", Duration.ofSeconds(5), 4, 2,
			Duration.ZERO, 2.0, 4000);
	private static final SimilarityRanker SIMILARITY = new SimilarityRanker(TestKnowledge.PROPERTIES);

	/** Candidates in similarity order, like vector search returns them. API-03 is only 4th by similarity. */
	private static final List<RetrievedChunk> CANDIDATES = List.of(
			chunk("ARC-03", 0.308), chunk("ARC-01", 0.288), chunk("API-01", 0.263), chunk("API-03", 0.254),
			chunk("ERR-03", 0.240), chunk("API-06", 0.230), chunk("COD-01", 0.210), chunk("COD-03", 0.203));

	private static final String DIFF = """
			diff --git a/src/main/java/demo/OrderController.java b/src/main/java/demo/OrderController.java
			--- a/src/main/java/demo/OrderController.java
			+++ b/src/main/java/demo/OrderController.java
			@@ -1,2 +1,3 @@
			 class OrderController {
			+  List<Order> export() { return repo.findAll(); }
			 }
			diff --git a/src/test/java/demo/OrderControllerTest.java b/src/test/java/demo/OrderControllerTest.java
			--- a/src/test/java/demo/OrderControllerTest.java
			+++ b/src/test/java/demo/OrderControllerTest.java
			@@ -1,1 +1,2 @@
			 class OrderControllerTest {
			+  void exports() {}
			""";

	private static RetrievedChunk chunk(String rule, double similarity) {
		return new RetrievedChunk(UUID.randomUUID(), "docs/rules.md", rule, rule + " heading", rule + " body text", similarity);
	}

	private static String rule(String passage) {
		return passage.substring(0, passage.indexOf(' '));
	}

	private static RelevanceScorer scores(Map<String, Double> byRule) {
		return (_, passage) -> {
			double s = byRule.getOrDefault(rule(passage), 0.1);
			return new RelevanceScorer.Score("jev-1.14.0", s, 0.6, Map.of("0", 0.1, "1", 0.2, "2", 0.3, "3", 0.4), 400);
		};
	}

	private static JevRanker ranker(RelevanceScorer scorer) {
		return new JevRanker(scorer, SIMILARITY, PROPS, 3);
	}

	@Test
	void keepsExpectedLevelAtLeastTwoBestFirstAtMostThree() {
		var outcome = ranker(scores(Map.of("API-03", 2.9, "COD-03", 2.4, "ERR-03", 2.4, "API-06", 2.1, "ARC-03", 1.99)))
				.rank(List.of(), CANDIDATES);

		assertThat(outcome).isInstanceOfSatisfying(Ranked.class, r -> {
			assertThat(r.ranker()).isEqualTo(RankingOutcome.Ranker.JEV);
			assertThat(r.model()).isEqualTo("jev-1.14.0");
			// API-03 first; the 2.4 tie goes to the more similar ERR-03; API-06 (2.1) is 4th and cut; ARC-03 is below 2.
			assertThat(r.kept()).extracting(RetrievedChunk::ruleId).containsExactly("API-03", "ERR-03", "COD-03");
			assertThat(r.decisions()).hasSize(8);
		});
	}

	@Test
	void nothingRelevantMeansNoEvidenceAtAll() {
		var outcome = ranker(scores(Map.of())).rank(List.of(), CANDIDATES);

		assertThat(outcome).isInstanceOf(Ranked.class);
		assertThat(outcome.kept()).isEmpty();
	}

	@Test
	void oneFailedCallFallsBackToSimilarityAndRecordsWhy() {
		RelevanceScorer flaky = (change, passage) -> {
			if (rule(passage).equals("COD-01")) {
				throw new JevException("Jev returned HTTP 500", 500, null);
			}
			return scores(Map.of("API-03", 3.0)).score(change, passage);
		};

		var outcome = ranker(flaky).rank(List.of(), CANDIDATES);

		assertThat(outcome).isInstanceOfSatisfying(FellBack.class, f -> {
			assertThat(f.reason()).isEqualTo("1 of 8 Jev calls failed; first: COD-01 Jev returned HTTP 500");
			assertThat(f.kept()).isEqualTo(SIMILARITY.select(CANDIDATES)); // exactly variant B's choice
			assertThat(f.decisions()).hasSize(7); // the answers that did arrive are kept for the record
		});
		var stored = RankingDecisions.of(outcome);
		assertThat(stored.outcome()).isEqualTo("FELL_BACK");
		assertThat(stored.kept()).containsExactly("ARC-03", "ARC-01", "API-01");
	}

	@Test
	void aTimeoutOnEveryCallFallsBack() {
		var outcome = ranker((_, _) -> {
			throw new JevException("Jev call failed: HttpTimeoutException: request timed out", 0, null);
		}).rank(List.of(), CANDIDATES);

		assertThat(outcome).isInstanceOfSatisfying(FellBack.class, f -> {
			assertThat(f.reason()).startsWith("8 of 8 Jev calls failed").contains("timed out");
			assertThat(f.model()).isNull();
			assertThat(f.decisions()).isEmpty();
		});
	}

	@Test
	void withoutAKeyJevIsNeverCalled() {
		var calls = new AtomicInteger();
		var noKey = new JevProperties("https://api.typesafe.ai", "", "jev-latest", Duration.ofSeconds(5), 4, 2, Duration.ZERO, 2.0, 4000);

		var outcome = new JevRanker((_, _) -> {
			calls.incrementAndGet();
			throw new AssertionError("must not be called");
		}, SIMILARITY, noKey, 3).rank(List.of(), CANDIDATES);

		assertThat(outcome).isInstanceOfSatisfying(FellBack.class, f -> assertThat(f.reason()).isEqualTo("TYPESAFE_API_KEY is not set"));
		assertThat(calls).hasValue(0);
	}

	@Test
	void callsRunConcurrentlyButNeverMoreThanTheLimit() {
		var inFlight = new AtomicInteger();
		var maxInFlight = new AtomicInteger();
		Set<String> threads = ConcurrentHashMap.newKeySet();
		RelevanceScorer slow = (change, passage) -> {
			maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
			threads.add(Thread.currentThread().toString());
			try {
				Thread.sleep(50);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			inFlight.decrementAndGet();
			return scores(Map.of()).score(change, passage);
		};

		ranker(slow).rank(List.of(), CANDIDATES);

		assertThat(maxInFlight.get()).isBetween(2, PROPS.concurrency());
		assertThat(threads).allMatch(t -> t.startsWith("VirtualThread"));
	}

	@Test
	void theChangeSentToJevPutsProductionCodeFirstAndIsBounded() {
		var files = DiffParser.parse(DIFF).files();

		String text = JevRanker.changeText(files, 4000);
		assertThat(text).startsWith("File: src/main/java/demo/OrderController.java\n  class OrderController {\n+   List<Order> export()")
				.contains("File: src/test/java/demo/OrderControllerTest.java");
		assertThat(JevRanker.changeText(files, 20)).hasSize(20);
	}

	@Test
	void emptyCandidatesNeedNoCalls() {
		var outcome = ranker((_, _) -> {
			throw new AssertionError("must not be called");
		}).rank(List.of(), List.of());

		assertThat(outcome).isInstanceOf(Ranked.class);
		assertThat(outcome.kept()).isEmpty();
	}

	@Test
	void afterThreeFailedRankingsJevIsNotCalledUntilTheCircuitCloses() {
		var calls = new AtomicInteger();
		RelevanceScorer down = (_, _) -> {
			calls.incrementAndGet();
			throw new JevException("Jev returned HTTP 503", 503, null);
		};
		var ranker = ranker(down);
		var files = DiffParser.parse(DIFF).files();
		for (int i = 0; i < 3; i++) {
			ranker.rank(files, CANDIDATES);
		}
		int callsWhileClosed = calls.get();

		var outcome = ranker.rank(files, CANDIDATES);

		assertThat(callsWhileClosed).isEqualTo(3 * CANDIDATES.size());
		assertThat(calls.get()).as("no call while open").isEqualTo(callsWhileClosed);
		assertThat(outcome).isInstanceOfSatisfying(FellBack.class, f -> {
			assertThat(f.reason()).contains("Jev circuit open");
			assertThat(f.kept()).isEqualTo(SIMILARITY.select(CANDIDATES));
			assertThat(f.decisions()).isEmpty();
		});
	}

	@Test
	void noCandidatesMeansNoCallAndNoBreakerNews() {
		var outcome = ranker((_, _) -> {
			throw new AssertionError("must not be called");
		}).rank(DiffParser.parse(DIFF).files(), List.of());

		assertThat(outcome).isInstanceOfSatisfying(Ranked.class, r -> assertThat(r.kept()).isEmpty());
	}
}
