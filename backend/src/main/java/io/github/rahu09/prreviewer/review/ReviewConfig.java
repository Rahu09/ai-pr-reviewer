package io.github.rahu09.prreviewer.review;

import io.github.rahu09.prreviewer.context.budget.ContextBudget;

/**
 * The effective settings of one review. Starts from {@link ReviewLimits} and the default retrieval mode (application
 * config) and can be overridden per dry-run request, which is how the evaluation switches variants (Chunk 10).
 *
 * <p>{@code retrievalMode} is a plain field on purpose: Chunk 12 replaces the publisher's {@code toString()} hash with
 * an explicit config-version function, and the mode must be part of it (a NONE and a SIMILARITY review of the same
 * commit are different reviews).
 */
public record ReviewConfig(int maxJavaFiles, int maxChangedLines, int maxInlineFindings, int maxPromptChars, RetrievalMode retrievalMode) {

	public ReviewConfig {
		if (maxJavaFiles < 1 || maxChangedLines < 1 || maxInlineFindings < 0 || maxPromptChars < 1) {
			throw new IllegalArgumentException("review config values must be positive");
		}
		// Runs stored before Chunk 8 have no mode in their config JSON: they were reviewed without guidelines.
		retrievalMode = retrievalMode == null ? RetrievalMode.NONE : retrievalMode;
	}

	/** Limits only, no guideline retrieval (variant A). */
	public ReviewConfig(int maxJavaFiles, int maxChangedLines, int maxInlineFindings, int maxPromptChars) {
		this(maxJavaFiles, maxChangedLines, maxInlineFindings, maxPromptChars, RetrievalMode.NONE);
	}

	public static ReviewConfig from(ReviewLimits limits, RetrievalMode defaultMode) {
		return new ReviewConfig(limits.maxJavaFiles(), limits.maxChangedLines(), limits.maxInlineFindings(), limits.maxPromptChars(), defaultMode);
	}

	public ContextBudget budget() {
		return new ContextBudget(maxJavaFiles, maxChangedLines, maxPromptChars);
	}

	/** What a request body may change. {@code null} means "keep the default". */
	public record Override(Integer maxJavaFiles, Integer maxChangedLines, Integer maxInlineFindings, Integer maxPromptChars,
			RetrievalMode retrievalMode) {

		public Override(Integer maxJavaFiles, Integer maxChangedLines, Integer maxInlineFindings, Integer maxPromptChars) {
			this(maxJavaFiles, maxChangedLines, maxInlineFindings, maxPromptChars, null);
		}

		public ReviewConfig applyTo(ReviewConfig base) {
			return new ReviewConfig(
					maxJavaFiles != null ? maxJavaFiles : base.maxJavaFiles(),
					maxChangedLines != null ? maxChangedLines : base.maxChangedLines(),
					maxInlineFindings != null ? maxInlineFindings : base.maxInlineFindings(),
					maxPromptChars != null ? maxPromptChars : base.maxPromptChars(),
					retrievalMode != null ? retrievalMode : base.retrievalMode());
		}
	}
}
