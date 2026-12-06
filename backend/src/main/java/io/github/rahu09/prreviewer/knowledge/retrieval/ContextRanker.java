package io.github.rahu09.prreviewer.knowledge.retrieval;

import io.github.rahu09.prreviewer.context.FileDiff;
import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome;
import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import java.util.List;

/**
 * Decides which retrieved candidates are given to the model, best first: {@link SimilarityRanker} (variant B) or
 * {@code JevRanker} (variant C, Chunk 9), which falls back to similarity. Keeping nothing is always allowed (PLAN §6
 * rule 4). A ranker gets the reviewed files themselves, because Jev judges a passage against the actual change, not
 * against the bounded vector-search queries.
 */
public interface ContextRanker {

	RankingOutcome rank(List<FileDiff> reviewed, List<RetrievedChunk> candidates);
}
