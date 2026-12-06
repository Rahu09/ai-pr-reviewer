package io.github.rahu09.prreviewer.knowledge.retrieval;

import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import java.util.List;

/**
 * Decides which retrieved candidates are given to the model, best first. {@link SimilarityRanker} now; Chunk 9 adds
 * a Jev ranker that falls back to similarity. Returning an empty list is always allowed (PLAN §6 rule 4).
 */
public interface ContextRanker {

	List<RetrievedChunk> rank(String query, List<RetrievedChunk> candidates);
}
