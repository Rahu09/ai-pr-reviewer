package io.github.rahu09.prreviewer.review.model;

import java.util.Objects;

/**
 * Which model setup a generator is configured with: part of the config version, so a new prompt or model makes the
 * same commit a different review. The model is the CONFIGURED one: the provider may answer with a more specific name,
 * which is what {@link GenerationResult#model()} records.
 */
public record GeneratorIdentity(String provider, String model, String promptVersion) {

	/** For generators that don't say (test stubs). */
	public static final GeneratorIdentity UNKNOWN = new GeneratorIdentity("unknown", "unknown", "unknown");

	public GeneratorIdentity {
		Objects.requireNonNull(provider, "provider");
		Objects.requireNonNull(model, "model");
		Objects.requireNonNull(promptVersion, "promptVersion");
	}
}
