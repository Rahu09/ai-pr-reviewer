package io.github.rahu09.prreviewer.knowledge;

import io.github.rahu09.prreviewer.context.FileDiff;
import io.github.rahu09.prreviewer.knowledge.index.GuidelineIngestor;
import io.github.rahu09.prreviewer.knowledge.model.EvidenceSet;
import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import io.github.rahu09.prreviewer.knowledge.retrieval.KnowledgeRetriever;
import io.github.rahu09.prreviewer.knowledge.retrieval.SimilarityRanker;
import io.github.rahu09.prreviewer.review.RetrievalMode;
import io.github.rahu09.prreviewer.review.ReviewSnapshot;
import io.github.rahu09.prreviewer.review.model.RunSource;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Entry point of guideline RAG for one review: load the base-side guidelines → make sure their index exists
 * (embedding only what is new) → vector search with queries built from the reviewed files → rank → numbered
 * evidence for the prompt.
 */
@Service
public class GuidelineContext implements EvidenceSelector {

	private static final Logger log = LoggerFactory.getLogger(GuidelineContext.class);

	private final GuidelineSource source;
	private final GuidelineIngestor ingestor;
	private final KnowledgeRetriever retriever;
	private final SimilarityRanker ranker;

	public GuidelineContext(GuidelineSource source, GuidelineIngestor ingestor, KnowledgeRetriever retriever, SimilarityRanker ranker) {
		this.source = source;
		this.ingestor = ingestor;
		this.retriever = retriever;
		this.ranker = ranker;
	}

	@Override
	public EvidenceSet select(RetrievalMode mode, RunSource runSource, ReviewSnapshot snapshot, List<FileDiff> reviewed) {
		return switch (mode) {
			case NONE -> EvidenceSet.none(mode);
			case SIMILARITY -> similarity(mode, runSource, snapshot, reviewed);
		};
	}

	private EvidenceSet similarity(RetrievalMode mode, RunSource runSource, ReviewSnapshot snapshot, List<FileDiff> reviewed) {
		var docs = source.load(runSource, snapshot);
		var index = ingestor.ingest(docs);
		List<String> queries = KnowledgeRetriever.buildQueries(reviewed);
		if (index.chunks() == 0 || queries.isEmpty()) {
			return new EvidenceSet(mode, index.indexVersion(), String.join("\n---\n", queries), List.of(), List.of());
		}
		List<RetrievedChunk> candidates = retriever.candidates(docs.repo(), index.indexVersion(), queries);
		String query = String.join("\n---\n", queries);
		List<RetrievedChunk> kept = ranker.rank(query, candidates);
		log.info("Retrieved {} candidates for {}, kept {}: {}", candidates.size(), snapshot.repo(), kept.size(),
				kept.stream().map(c -> "%s(%.2f)".formatted(c.ruleId(), c.similarity())).toList());
		return EvidenceSet.of(mode, index.indexVersion(), query, candidates, kept);
	}
}
