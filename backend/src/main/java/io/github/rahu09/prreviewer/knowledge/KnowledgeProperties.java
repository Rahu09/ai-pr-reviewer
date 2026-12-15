package io.github.rahu09.prreviewer.knowledge;

import io.github.rahu09.prreviewer.review.RetrievalMode;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Guideline RAG settings (Chunk 8).
 *
 * @param mode               default retrieval mode of a review; a dry-run request may override it (evaluation variants)
 * @param similarityThreshold minimum cosine similarity a chunk needs to be given to the model (tuned on the dev fixtures)
 * @param candidates         how many nearest chunks vector search returns (ADR-0006: top 8)
 * @param keep               how many of them the ranker may keep (ADR-0006: at most 3)
 * @param keywordCandidates  how many keyword-matched chunks are added to the vector ones (ADR-0024, rejected: 0 = off; 4 was measured)
 * @param guidelinePaths     guideline files read from the base branch of a real PR
 * @param fixtureGuidelinesDir the frozen guideline copy used for fixture and pasted-diff reviews
 */
@ConfigurationProperties("reviewer.knowledge")
public record KnowledgeProperties(
		@DefaultValue("NONE") RetrievalMode mode,
		@DefaultValue("0.20") double similarityThreshold,
		@DefaultValue("8") int candidates,
		@DefaultValue("3") int keep,
		@DefaultValue("0") int keywordCandidates,
		@DefaultValue({"docs/engineering-guidelines.md", "docs/api-conventions.md", "docs/error-handling.md", "docs/architecture-decisions.md"})
		List<String> guidelinePaths,
		@DefaultValue("../evaluation/datasets/guidelines") String fixtureGuidelinesDir) {

	public KnowledgeProperties {
		if (similarityThreshold < -1 || similarityThreshold > 1) {
			throw new IllegalArgumentException("similarity threshold must be within [-1, 1]");
		}
		if (candidates < 1 || keep < 0 || keep > candidates) {
			throw new IllegalArgumentException("need candidates >= 1 and 0 <= keep <= candidates");
		}
		if (keywordCandidates < 0) {
			throw new IllegalArgumentException("keyword candidates must be >= 0");
		}
		guidelinePaths = List.copyOf(guidelinePaths);
	}
}
