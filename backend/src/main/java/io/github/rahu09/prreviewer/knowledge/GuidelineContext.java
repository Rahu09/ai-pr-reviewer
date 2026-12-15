package io.github.rahu09.prreviewer.knowledge;

import io.github.rahu09.prreviewer.context.FileDiff;
import io.github.rahu09.prreviewer.knowledge.index.GuidelineIngestor;
import io.github.rahu09.prreviewer.knowledge.jev.JevRanker;
import io.github.rahu09.prreviewer.knowledge.model.EvidenceSet;
import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome;
import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import io.github.rahu09.prreviewer.knowledge.retrieval.ContextRanker;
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
 * evidence for the prompt. The mode picks the ranker: similarity (variant B) or Jev with similarity fallback (variant C).
 */
@Service
public class GuidelineContext implements EvidenceSelector {

	private static final Logger log = LoggerFactory.getLogger(GuidelineContext.class);

	private final GuidelineSource source;
	private final GuidelineIngestor ingestor;
	private final KnowledgeRetriever retriever;
	private final SimilarityRanker similarity;
	private final JevRanker jev;

	public GuidelineContext(GuidelineSource source, GuidelineIngestor ingestor, KnowledgeRetriever retriever, SimilarityRanker similarity,
			JevRanker jev) {
		this.source = source;
		this.ingestor = ingestor;
		this.retriever = retriever;
		this.similarity = similarity;
		this.jev = jev;
	}

	@Override
	public EvidenceSet select(RetrievalMode mode, RunSource runSource, ReviewSnapshot snapshot, List<FileDiff> reviewed) {
		return switch (mode) {
			case NONE -> EvidenceSet.none(mode);
			case SIMILARITY -> retrieve(mode, similarity, runSource, snapshot, reviewed);
			case JEV -> retrieve(mode, jev, runSource, snapshot, reviewed);
		};
	}

	private EvidenceSet retrieve(RetrievalMode mode, ContextRanker ranker, RunSource runSource, ReviewSnapshot snapshot, List<FileDiff> reviewed) {
		var docs = source.load(runSource, snapshot);
		var index = ingestor.ingest(docs);
		List<String> queries = KnowledgeRetriever.buildQueries(reviewed);
		if (index.chunks() == 0 || queries.isEmpty()) {
			return new EvidenceSet(mode, index.indexVersion(), String.join("\n---\n", queries), List.of(), List.of(), null);
		}
		List<RetrievedChunk> candidates = retriever.candidates(docs.repo(), index.indexVersion(), queries, KnowledgeRetriever.keywordText(reviewed));
		String query = String.join("\n---\n", queries);
		RankingOutcome ranking = ranker.rank(reviewed, candidates);
		String how = switch (ranking) {
			case RankingOutcome.Ranked r -> r.ranker().name();
			case RankingOutcome.FellBack f -> "SIMILARITY (Jev fallback: " + f.reason() + ")";
		};
		log.info("Retrieved {} candidates for {}, {} kept {}: {}", candidates.size(), snapshot.repo(), how, ranking.kept().size(),
				ranking.kept().stream().map(c -> "%s(%.2f)".formatted(c.ruleId(), c.similarity())).toList());
		return EvidenceSet.of(mode, index.indexVersion(), query, candidates, ranking);
	}
}
