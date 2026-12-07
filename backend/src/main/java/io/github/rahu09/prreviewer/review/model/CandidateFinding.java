package io.github.rahu09.prreviewer.review.model;

import io.github.rahu09.prreviewer.publishing.FindingValidator;
import java.util.List;
import java.util.Objects;

/**
 * One finding as the model proposed it (prompt review-v4; {@code evidenceRefs} since Chunk 8, {@code severity} since
 * review-v4, ADR-0023, kept raw here and parsed by the validator). LLM-facing, so deliberately lenient: every field is a
 * String and a missing value becomes "" (parse leniently, validate strictly: {@code FindingValidator} maps
 * {@code category} to an enum and {@code locationId} to a real location, or suppresses with a reason).
 * The model returns a location ID such as "L12", never a line number (ADR-0008).
 */
public record CandidateFinding(
		String locationId,
		String category,
		String severity,
		String title,
		String explanation,
		String suggestedFix,
		String suggestedTest,
		List<String> evidenceRefs) {

	public CandidateFinding {
		locationId = orEmpty(locationId);
		category = orEmpty(category);
		severity = orEmpty(severity);
		title = orEmpty(title);
		explanation = orEmpty(explanation);
		suggestedFix = orEmpty(suggestedFix);
		suggestedTest = orEmpty(suggestedTest);
		evidenceRefs = evidenceRefs == null ? List.of() : evidenceRefs.stream().filter(Objects::nonNull).map(String::strip).toList();
	}

	/** A finding without a severity (prompt review-v3 and earlier). */
	public CandidateFinding(String locationId, String category, String title, String explanation, String suggestedFix, String suggestedTest,
			List<String> evidenceRefs) {
		this(locationId, category, "", title, explanation, suggestedFix, suggestedTest, evidenceRefs);
	}

	/** A finding that cites no guideline evidence (prompt review-v2 and earlier). */
	public CandidateFinding(String locationId, String category, String title, String explanation, String suggestedFix, String suggestedTest) {
		this(locationId, category, "", title, explanation, suggestedFix, suggestedTest, List.of());
	}

	private static String orEmpty(String value) {
		return value == null ? "" : value.strip();
	}
}
