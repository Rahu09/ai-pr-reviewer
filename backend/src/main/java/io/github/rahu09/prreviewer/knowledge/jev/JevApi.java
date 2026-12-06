package io.github.rahu09.prreviewer.knowledge.jev;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;

/**
 * The wire format of {@code POST /v1/systemone} for one Score question, as documented at docs.typesafe.ai/api
 * (re-checked 2026-12-06). Notable: {@code probabilities} and {@code legend} are maps keyed by the level as a string
 * ("0".."3"), and {@code score} is already the expected level (Σ level × probability), so it can be fractional.
 */
final class JevApi {

	private JevApi() {
	}

	record Request(String model, State state, Map<String, ScoreQuestion> questions) {
	}

	/** Free-form context the question refers to: the change and one guideline passage. */
	record State(String change, String passage) {
	}

	record ScoreQuestion(String type, String instructions, List<String> criteria) {
	}

	record Response(String model, Map<String, ScoreAnswer> answers, Usage usage) {
	}

	record ScoreAnswer(String type, double score, double confidence, Map<String, String> legend, Map<String, Double> probabilities) {
	}

	record Usage(@JsonProperty("input_tokens") int inputTokens, @JsonProperty("output_tokens") int outputTokens) {
	}
}
