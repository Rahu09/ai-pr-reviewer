package io.github.rahu09.prreviewer.knowledge.model;

import java.util.Objects;
import java.util.UUID;

/** A stored chunk returned by vector search, with its cosine similarity to the query (1 = same direction). */
public record RetrievedChunk(UUID id, String sourcePath, String ruleId, String heading, String content, double similarity) {

	public RetrievedChunk {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(sourcePath, "sourcePath");
		Objects.requireNonNull(ruleId, "ruleId");
		Objects.requireNonNull(heading, "heading");
		Objects.requireNonNull(content, "content");
	}
}
