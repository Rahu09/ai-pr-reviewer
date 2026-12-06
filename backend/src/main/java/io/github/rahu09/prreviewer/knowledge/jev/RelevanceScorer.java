package io.github.rahu09.prreviewer.knowledge.jev;

import java.util.Map;

/**
 * Scores how relevant one guideline passage is to a code change on the 0-3 rubric of PLAN §7. Implemented by
 * {@link JevClient}; tests pass a lambda, so the ranking policy is tested without HTTP.
 */
@FunctionalInterface
public interface RelevanceScorer {

	/** @throws JevException if no answer could be obtained (after retries) */
	Score score(String change, String passage);

	/** One answer: the actual model version, the expected level, its concentration and the per-level probabilities. */
	record Score(String model, double score, double confidence, Map<String, Double> probabilities, int inputTokens) {

		public Score {
			probabilities = Map.copyOf(probabilities);
		}
	}
}
