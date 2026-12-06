package io.github.rahu09.prreviewer.knowledge.model;

import java.util.Objects;

/** A chunk given to the model as evidence, under a short per-run ID ({@code E1}, {@code E2}...) that findings cite. */
public record EvidencePassage(String id, RetrievedChunk chunk) {

	public EvidencePassage {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(chunk, "chunk");
	}
}
