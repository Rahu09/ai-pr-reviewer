package io.github.rahu09.prreviewer.knowledge.retrieval;

import io.github.rahu09.prreviewer.context.FileDiff;
import io.github.rahu09.prreviewer.knowledge.KnowledgeProperties;
import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome;
import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import java.util.Comparator;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Variant B: keep the top {@code keep} candidates whose cosine similarity reaches the threshold. The threshold is a
 * noise floor, not a relevance test: on the dev fixtures relevant and unrelated rules score in the same range
 * (0.23-0.49 vs up to 0.59), so it sits just below the lowest relevant score. Similar is not the same as relevant,
 * which is exactly what a threshold can't fix and Chunk 9's Jev ranker is for.
 */
@Component
public class SimilarityRanker implements ContextRanker {

	private static final Comparator<RetrievedChunk> BEST_FIRST =
			Comparator.comparingDouble(RetrievedChunk::similarity).reversed()
					.thenComparing(RetrievedChunk::ruleId)
					.thenComparing(RetrievedChunk::sourcePath);

	private final double threshold;
	private final int keep;

	@Autowired
	public SimilarityRanker(KnowledgeProperties properties) {
		this(properties.similarityThreshold(), properties.keep());
	}

	SimilarityRanker(double threshold, int keep) {
		this.threshold = threshold;
		this.keep = keep;
	}

	@Override
	public RankingOutcome rank(List<FileDiff> reviewed, List<RetrievedChunk> candidates) {
		return new RankingOutcome.Ranked(RankingOutcome.Ranker.SIMILARITY, null, select(candidates), List.of());
	}

	/** The similarity choice on its own: also what {@code JevRanker} falls back to. */
	public List<RetrievedChunk> select(List<RetrievedChunk> candidates) {
		return candidates.stream()
				.filter(c -> c.similarity() >= threshold)
				.sorted(BEST_FIRST)
				.limit(keep)
				.toList();
	}
}
