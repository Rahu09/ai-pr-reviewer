package io.github.rahu09.prreviewer.knowledge.model;

import io.github.rahu09.prreviewer.review.RetrievalMode;
import io.github.rahu09.prreviewer.review.model.Severity;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The guideline context of one review: what vector search returned ({@code candidates}, for recall@k) and what was
 * kept and given to the model ({@code passages}). An empty set is a valid outcome (PLAN §6 rule 4).
 * {@code ranking} is what the ranker decided (Chunk 9); {@code null} when no ranker ran (mode NONE, or no candidates).
 */
public record EvidenceSet(RetrievalMode mode, String indexVersion, String query, List<RetrievedChunk> candidates, List<EvidencePassage> passages,
		RankingOutcome ranking) {

	public EvidenceSet {
		Objects.requireNonNull(mode, "mode");
		candidates = List.copyOf(candidates);
		passages = List.copyOf(passages);
	}

	/** Variant A, or nothing to retrieve from. */
	public static EvidenceSet none(RetrievalMode mode) {
		return new EvidenceSet(mode, null, null, List.of(), List.of(), null);
	}

	/** Numbers the chunks the ranker kept E1, E2 ... in rank order. */
	public static EvidenceSet of(RetrievalMode mode, String indexVersion, String query, List<RetrievedChunk> candidates, RankingOutcome ranking) {
		return new EvidenceSet(mode, indexVersion, query, candidates, number(ranking.kept()), ranking);
	}

	/** Without a ranking record (tests that only care about the passages). */
	public static EvidenceSet of(RetrievalMode mode, String indexVersion, String query, List<RetrievedChunk> candidates, List<RetrievedChunk> kept) {
		return new EvidenceSet(mode, indexVersion, query, candidates, number(kept), null);
	}

	private static List<EvidencePassage> number(List<RetrievedChunk> kept) {
		return IntStream.range(0, kept.size())
				.mapToObj(i -> new EvidencePassage("E" + (i + 1), kept.get(i)))
				.toList();
	}

	/** The only evidence IDs a finding may cite in this run. */
	public Set<String> ids() {
		return passages.stream().map(EvidencePassage::id).collect(Collectors.toUnmodifiableSet());
	}

	/**
	 * The severity of each supplied passage's rule, by evidence ID (ADR-0023). Rules without a severity are absent: they
	 * set no floor.
	 */
	public Map<String, Severity> severities() {
		return passages.stream()
				.filter(p -> p.chunk().severity() != null)
				.collect(Collectors.toUnmodifiableMap(EvidencePassage::id, p -> p.chunk().severity()));
	}

	/**
	 * The evidence block of the prompt. Guidelines come from the trusted base branch (ADR-0006). Since review-v4 each
	 * passage also states its rule's severity (ADR-0023).
	 */
	public String promptText() {
		if (passages.isEmpty()) {
			return "(no guideline passages were selected for this change)";
		}
		return passages.stream()
				.map(p -> "[%s] %s (%s%s)\n%s".formatted(p.id(), p.chunk().heading(), p.chunk().sourcePath(),
						p.chunk().severity() == null ? "" : ", severity " + p.chunk().severity(), p.chunk().content()))
				.collect(Collectors.joining("\n\n"));
	}
}
