package io.github.rahu09.prreviewer.review;

import io.github.rahu09.prreviewer.context.location.AnnotatedDiff;
import io.github.rahu09.prreviewer.knowledge.model.EvidenceSet;
import io.github.rahu09.prreviewer.review.model.GenerationResult;
import io.github.rahu09.prreviewer.review.model.GeneratorIdentity;

/** Turns an annotated diff into candidate findings. The only place the engine talks to an LLM (ADR-0016, ADR-0018). */
public interface ReviewGenerator {

	/**
	 * @param annotatedDiff the diff with a location ID on every commentable line (see {@code AnnotatedDiff})
	 * @param evidence      the guideline passages selected for this change (may be empty), each with an ID findings may cite
	 * @throws ReviewGenerationException if the provider fails or keeps returning malformed output
	 */
	GenerationResult generate(String annotatedDiff, EvidenceSet evidence);

	/**
	 * The configured provider, model and prompt version: part of the config version (queue key and publish marker).
	 * A default so test stubs can stay lambdas; the real generator overrides it.
	 */
	default GeneratorIdentity identity() {
		return GeneratorIdentity.UNKNOWN;
	}
}
