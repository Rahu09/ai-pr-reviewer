package io.github.rahu09.prreviewer.knowledge.model;

import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome.Decision;
import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome.FellBack;
import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome.Ranked;
import java.util.List;

/**
 * The stored form of a {@link RankingOutcome}: {@code review_runs.ranking_decisions} and the dry-run report's
 * {@code ranking}. Keeps the raw Jev answers and the actual model version, so a run can be explained later and
 * Chunk 10 can compare B and C without calling Jev again.
 *
 * @param outcome        {@code RANKED} or {@code FELL_BACK}
 * @param fallbackReason why Jev was not used; {@code null} when it was
 * @param kept           rule IDs (or headings) that reached the prompt, best first
 */
public record RankingDecisions(String ranker, String outcome, String model, String fallbackReason, List<String> kept, List<Decision> decisions) {

	public RankingDecisions {
		kept = List.copyOf(kept);
		decisions = List.copyOf(decisions);
	}

	public static RankingDecisions of(RankingOutcome ranking) {
		return switch (ranking) {
			case Ranked(var ranker, var model, var kept, var decisions) -> new RankingDecisions(ranker.name(), "RANKED", model, null, labels(kept), decisions);
			case FellBack(var reason, var model, var kept, var decisions) -> new RankingDecisions(RankingOutcome.Ranker.JEV.name(), "FELL_BACK", model, reason,
					labels(kept), decisions);
		};
	}

	private static List<String> labels(List<RetrievedChunk> kept) {
		return kept.stream().map(c -> c.ruleId().isEmpty() ? c.heading() : c.ruleId()).toList();
	}
}
