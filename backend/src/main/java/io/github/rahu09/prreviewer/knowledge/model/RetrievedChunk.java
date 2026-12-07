package io.github.rahu09.prreviewer.knowledge.model;

import io.github.rahu09.prreviewer.review.model.Severity;
import java.util.Objects;
import java.util.UUID;

/**
 * A stored chunk returned by vector search, with its cosine similarity to the query (1 = same direction) and its rule's
 * severity ({@code null} when the rule has none, ADR-0023).
 */
public record RetrievedChunk(UUID id, String sourcePath, String ruleId, String heading, String content, double similarity, Severity severity) {

	public RetrievedChunk {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(sourcePath, "sourcePath");
		Objects.requireNonNull(ruleId, "ruleId");
		Objects.requireNonNull(heading, "heading");
		Objects.requireNonNull(content, "content");
	}

	/** A chunk of a rule without a severity. */
	public RetrievedChunk(UUID id, String sourcePath, String ruleId, String heading, String content, double similarity) {
		this(id, sourcePath, ruleId, heading, content, similarity, null);
	}
}
