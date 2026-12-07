package io.github.rahu09.prreviewer.review.model;

import java.util.Arrays;
import java.util.Optional;

/**
 * How much a finding matters (ADR-0023). Declared most severe first, so {@link #compareTo} sorts HIGH before LOW.
 * The model proposes it, a cited guideline rule sets a floor, and Java uses it to choose the inline comments.
 */
public enum Severity {
	HIGH, MEDIUM, LOW;

	/** What a finding gets when the model gave no usable severity. */
	public static final Severity DEFAULT = MEDIUM;

	/** Case- and space-tolerant, because the value comes from a model or a markdown file. */
	public static Optional<Severity> parse(String raw) {
		String normalized = raw == null ? "" : raw.strip().toUpperCase();
		return Arrays.stream(values()).filter(s -> s.name().equals(normalized)).findFirst();
	}

	/** The more severe of the two. */
	public Severity atLeast(Severity floor) {
		return floor != null && floor.compareTo(this) < 0 ? floor : this;
	}
}
