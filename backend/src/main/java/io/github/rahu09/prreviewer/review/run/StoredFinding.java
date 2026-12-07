package io.github.rahu09.prreviewer.review.run;

import io.github.rahu09.prreviewer.review.model.FindingStatus;
import io.github.rahu09.prreviewer.review.model.Severity;
import java.util.UUID;

/**
 * One row of {@code review_findings}. Suppressed findings are stored too, with the reason they were rejected.
 * {@code severity} is the final severity ({@code null} when suppressed or before review-v4); {@code modelSeverity} is
 * what the model said, raw (ADR-0023).
 */
public record StoredFinding(
		UUID id,
		UUID runId,
		int position,
		String locationId,
		String filePath,
		Integer line,
		String side,
		String category,
		String title,
		String explanation,
		String suggestedFix,
		String suggestedTest,
		FindingStatus status,
		String reason,
		Severity severity,
		String modelSeverity) {

	public StoredFinding {
		modelSeverity = modelSeverity == null ? "" : modelSeverity;
	}

	/** A finding stored without a severity (before review-v4). */
	public StoredFinding(UUID id, UUID runId, int position, String locationId, String filePath, Integer line, String side, String category,
			String title, String explanation, String suggestedFix, String suggestedTest, FindingStatus status, String reason) {
		this(id, runId, position, locationId, filePath, line, side, category, title, explanation, suggestedFix, suggestedTest, status, reason,
				null, "");
	}
}
