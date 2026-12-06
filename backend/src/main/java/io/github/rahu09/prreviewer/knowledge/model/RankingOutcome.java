package io.github.rahu09.prreviewer.knowledge.model;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What a {@code ContextRanker} decided for one review: which candidates reach the prompt, and why (PLAN §7, ADR-0007).
 * Closed on purpose: the ranker either ranked the candidates itself, or Jev failed and similarity ranked them instead.
 * Every caller handles both with an exhaustive {@code switch}, so a fallback can never be silently mistaken for a Jev
 * ranking.
 */
public sealed interface RankingOutcome {

	/** The chunks given to the model, best first. May be empty (PLAN §6 rule 4). */
	List<RetrievedChunk> kept();

	enum Ranker {
		SIMILARITY, JEV
	}

	/**
	 * The ranker did its job. {@code model} is the actual Jev version that answered ({@code null} for similarity), and
	 * {@code decisions} are the raw Jev answers for every candidate (empty for similarity).
	 */
	record Ranked(Ranker ranker, String model, List<RetrievedChunk> kept, List<Decision> decisions) implements RankingOutcome {

		public Ranked {
			Objects.requireNonNull(ranker, "ranker");
			kept = List.copyOf(kept);
			decisions = List.copyOf(decisions);
		}
	}

	/**
	 * Jev could not rank (no key, timeout, HTTP error after retries), so {@code kept} is what similarity ranking chose.
	 * {@code decisions} holds the Jev answers that did arrive, for the record; they were not used.
	 */
	record FellBack(String reason, String model, List<RetrievedChunk> kept, List<Decision> decisions) implements RankingOutcome {

		public FellBack {
			Objects.requireNonNull(reason, "reason");
			kept = List.copyOf(kept);
			decisions = List.copyOf(decisions);
		}
	}

	/**
	 * Jev's raw answer for one candidate. {@code score} is Jev's expected level (Σ level × probability, 0-3),
	 * {@code probabilities} the per-level distribution keyed "0".."3" as the API returns it, {@code confidence} how
	 * concentrated that distribution is (not the probability of being right).
	 */
	record Decision(String ruleId, String sourcePath, double similarity, String model, double score, double confidence,
			Map<String, Double> probabilities, int inputTokens) {

		public Decision {
			Objects.requireNonNull(ruleId, "ruleId");
			Objects.requireNonNull(sourcePath, "sourcePath");
			probabilities = Map.copyOf(probabilities);
		}
	}
}
