package io.github.rahu09.prreviewer.knowledge.model;

import io.github.rahu09.prreviewer.review.RetrievalMode;
import java.util.List;

/**
 * What retrieval did for a run, without the passage texts: stored as {@code review_runs.retrieval} and returned by the
 * dry-run API. {@code candidates} (all vector-search hits, best first) is what recall@k is computed on in Chunk 10;
 * {@code selected} is what the model saw.
 */
public record RetrievalSummary(RetrievalMode mode, String indexVersion, String query, List<Hit> candidates, List<Hit> selected) {

	public record Hit(String evidenceId, String ruleId, String sourcePath, String heading, double similarity) {
	}

	public RetrievalSummary {
		candidates = List.copyOf(candidates);
		selected = List.copyOf(selected);
	}

	public static RetrievalSummary of(EvidenceSet evidence) {
		return new RetrievalSummary(evidence.mode(), evidence.indexVersion(), evidence.query(),
				evidence.candidates().stream().map(c -> hit(null, c)).toList(),
				evidence.passages().stream().map(p -> hit(p.id(), p.chunk())).toList());
	}

	private static Hit hit(String evidenceId, RetrievedChunk c) {
		return new Hit(evidenceId, c.ruleId(), c.sourcePath(), c.heading(), Math.round(c.similarity() * 10_000) / 10_000.0);
	}
}
