package io.github.rahu09.prreviewer.knowledge;

import io.github.rahu09.prreviewer.context.FileDiff;
import io.github.rahu09.prreviewer.knowledge.model.EvidenceSet;
import io.github.rahu09.prreviewer.review.RetrievalMode;
import io.github.rahu09.prreviewer.review.ReviewSnapshot;
import io.github.rahu09.prreviewer.review.model.RunSource;
import java.util.List;

/** What the orchestrator needs from guideline RAG: the evidence for one review. Implemented by {@link GuidelineContext}. */
@FunctionalInterface
public interface EvidenceSelector {

	EvidenceSet select(RetrievalMode mode, RunSource source, ReviewSnapshot snapshot, List<FileDiff> reviewed);

	/** For tests and callers that never retrieve. */
	static EvidenceSelector none() {
		return (mode, _, _, _) -> EvidenceSet.none(mode);
	}
}
