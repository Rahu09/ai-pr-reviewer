package io.github.rahu09.prreviewer.review.api;

import io.github.rahu09.prreviewer.context.budget.SkippedFile;
import io.github.rahu09.prreviewer.knowledge.model.RankingDecisions;
import io.github.rahu09.prreviewer.knowledge.model.RetrievalSummary;
import io.github.rahu09.prreviewer.publishing.ValidationResult.Publishable;
import io.github.rahu09.prreviewer.publishing.ValidationResult.SummaryOnly;
import io.github.rahu09.prreviewer.publishing.ValidationResult.Suppressed;
import io.github.rahu09.prreviewer.publishing.ValidationResult;
import io.github.rahu09.prreviewer.review.ReviewOutcome;
import io.github.rahu09.prreviewer.review.fixture.FixtureMeta;
import io.github.rahu09.prreviewer.review.model.GenerationResult;
import java.util.List;
import java.util.UUID;

/**
 * The JSON a dry run returns (and the Python evaluation will read later): every finding with its status and reason,
 * what retrieval found and, for SIMILARITY and JEV runs, what the ranker decided ({@code null} otherwise).
 */
public record ReviewReport(
		UUID runId,
		String provider,
		String model,
		String promptVersion,
		int inputTokens,
		int outputTokens,
		int allowedLocations,
		List<String> filesReviewed,
		List<SkippedFile> filesSkipped,
		List<FindingView> findings,
		RetrievalSummary retrieval,
		RankingDecisions ranking,
		FixtureMeta expected) {

	public record FindingView(
			String status,
			String reason,
			String locationId,
			String path,
			Integer line,
			String side,
			String category,
			String severity,
			String modelSeverity,
			String title,
			String explanation,
			String suggestedFix,
			String suggestedTest,
			List<String> evidenceRefs) {
	}

	public static ReviewReport from(ReviewOutcome outcome, FixtureMeta expected) {
		GenerationResult g = outcome.generation();
		return new ReviewReport(outcome.runId(), g.provider(), g.model(), g.promptVersion(), g.inputTokens(), g.outputTokens(),
				outcome.allowedLocations(), outcome.filesReviewed(), outcome.filesSkipped(),
				outcome.results().stream().map(ReviewReport::view).toList(), RetrievalSummary.of(outcome.evidence()),
				outcome.evidence().ranking() == null ? null : RankingDecisions.of(outcome.evidence().ranking()), expected);
	}

	private static FindingView view(ValidationResult result) {
		return switch (result) {
			case Publishable(var f, var category, var severity, var loc) -> new FindingView("PUBLISHABLE", null, loc.id(), loc.path(),
					loc.line(), loc.side().name(), category.name(), severity.name(), f.severity(), f.title(), f.explanation(), f.suggestedFix(), f.suggestedTest(), f.evidenceRefs());
			case SummaryOnly(var f, var category, var severity, var reason) -> new FindingView("SUMMARY_ONLY", reason, f.locationId(), null,
					null, null, category.name(), severity.name(), f.severity(), f.title(), f.explanation(), f.suggestedFix(), f.suggestedTest(), f.evidenceRefs());
			case Suppressed(var f, var reason) -> new FindingView("SUPPRESSED", reason, f.locationId(), null,
					null, null, f.category(), null, f.severity(), f.title(), f.explanation(), f.suggestedFix(), f.suggestedTest(), f.evidenceRefs());
		};
	}
}
