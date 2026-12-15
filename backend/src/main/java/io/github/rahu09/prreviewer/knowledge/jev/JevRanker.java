package io.github.rahu09.prreviewer.knowledge.jev;

import io.github.rahu09.prreviewer.context.DiffLine;
import io.github.rahu09.prreviewer.context.FileDiff;
import io.github.rahu09.prreviewer.knowledge.KnowledgeProperties;
import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome;
import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome.Decision;
import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome.FellBack;
import io.github.rahu09.prreviewer.knowledge.model.RankingOutcome.Ranked;
import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import io.github.rahu09.prreviewer.knowledge.retrieval.ContextRanker;
import io.github.rahu09.prreviewer.knowledge.retrieval.SimilarityRanker;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Gatherers;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Variant C (PLAN §7, ADR-0007): Jev scores every similarity candidate (up to 8) against the change, concurrently;
 * Java keeps the passages whose expected level is at least {@code minScore} (2 = "contains an applicable rule"),
 * best expected level first with similarity breaking ties, at most {@code keep}. Keeping nothing is allowed.
 *
 * <p>If Jev is not configured or any call fails for good, the whole ranking falls back to {@link SimilarityRanker}
 * and says why ({@link FellBack}). Mixing Jev scores for some candidates with similarity for others would compare
 * two different scales, so a partial answer is recorded but not used. After several fallbacks in a row,
 * {@link JevCircuitBreaker} skips Jev for a while, so an outage doesn't slow every review down.
 */
@Component
public class JevRanker implements ContextRanker {

	private static final Logger log = LoggerFactory.getLogger(JevRanker.class);

	/** One candidate's call: Jev answered, or it did not. */
	private sealed interface Call {
		RetrievedChunk chunk();
	}

	private record Scored(RetrievedChunk chunk, RelevanceScorer.Score score) implements Call {
	}

	private record Failed(RetrievedChunk chunk, String error) implements Call {
	}

	private static final Comparator<Scored> BEST_FIRST =
			Comparator.comparingDouble((Scored s) -> s.score().score()).reversed()
					.thenComparing(Comparator.comparingDouble((Scored s) -> s.chunk().similarity()).reversed())
					.thenComparing(s -> s.chunk().ruleId());

	private final RelevanceScorer jev;
	private final SimilarityRanker fallback;
	private final JevProperties properties;
	private final int keep;
	private final JevCircuitBreaker breaker;

	@Autowired
	public JevRanker(JevClient jev, SimilarityRanker fallback, JevProperties properties, KnowledgeProperties knowledge,
			JevCircuitBreaker breaker) {
		this((RelevanceScorer) jev, fallback, properties, knowledge.keep(), breaker);
	}

	JevRanker(RelevanceScorer jev, SimilarityRanker fallback, JevProperties properties, int keep) {
		this(jev, fallback, properties, keep, new JevCircuitBreaker(properties));
	}

	JevRanker(RelevanceScorer jev, SimilarityRanker fallback, JevProperties properties, int keep, JevCircuitBreaker breaker) {
		this.jev = jev;
		this.fallback = fallback;
		this.properties = properties;
		this.keep = keep;
		this.breaker = breaker;
	}

	@Override
	public RankingOutcome rank(List<FileDiff> reviewed, List<RetrievedChunk> candidates) {
		if (!properties.configured()) {
			return new FellBack("TYPESAFE_API_KEY is not set", null, fallback.select(candidates), List.of());
		}
		if (candidates.isEmpty()) {
			return new Ranked(RankingOutcome.Ranker.JEV, null, List.of(), List.of()); // nothing to ask: no call, no breaker news
		}
		var skip = breaker.skipReason();
		if (skip.isPresent()) {
			return new FellBack(skip.get(), null, fallback.select(candidates), List.of());
		}
		String change = changeText(reviewed, properties.maxChangeChars());
		// mapConcurrent runs each call on its own virtual thread, at most `concurrency` at once, and keeps input order.
		List<Call> calls = candidates.stream()
				.gather(Gatherers.mapConcurrent(properties.concurrency(), c -> call(change, c)))
				.toList();

		List<Scored> scored = calls.stream().filter(Scored.class::isInstance).map(Scored.class::cast).toList();
		List<Decision> decisions = scored.stream().map(JevRanker::decision).toList();
		String model = scored.stream().map(s -> s.score().model()).distinct().sorted().collect(Collectors.joining(","));
		List<Failed> failed = calls.stream().filter(Failed.class::isInstance).map(Failed.class::cast).toList();
		if (!failed.isEmpty()) {
			String reason = "%d of %d Jev calls failed; first: %s".formatted(failed.size(), calls.size(), failed.getFirst().error());
			log.warn("Jev ranking fell back to similarity: {}", reason);
			breaker.recordFailure();
			return new FellBack(reason, model.isEmpty() ? null : model, fallback.select(candidates), decisions);
		}
		breaker.recordSuccess();
		List<RetrievedChunk> kept = scored.stream()
				.filter(s -> s.score().score() >= properties.minScore())
				.sorted(BEST_FIRST)
				.limit(keep)
				.map(Scored::chunk)
				.toList();
		return new Ranked(RankingOutcome.Ranker.JEV, model.isEmpty() ? null : model, kept, decisions);
	}

	private Call call(String change, RetrievedChunk candidate) {
		try {
			return new Scored(candidate, jev.score(change, candidate.content()));
		}
		catch (RuntimeException e) {
			// Never let one call's failure escape the gatherer: it would cancel the others and lose their answers.
			return new Failed(candidate, "%s %s".formatted(label(candidate), e.getMessage()));
		}
	}

	private static Decision decision(Scored s) {
		RetrievedChunk c = s.chunk();
		RelevanceScorer.Score score = s.score();
		return new Decision(label(c), c.sourcePath(), Math.round(c.similarity() * 10_000) / 10_000.0, score.model(), score.score(),
				score.confidence(), score.probabilities(), score.inputTokens());
	}

	private static String label(RetrievedChunk c) {
		return c.ruleId().isEmpty() ? c.heading() : c.ruleId();
	}

	/**
	 * The change as Jev sees it: production files first, then tests; per file its path and its hunks with diff
	 * markers. Cut at {@code maxChars}, because the same text is sent with every candidate (cost = candidates × this).
	 */
	public static String changeText(List<FileDiff> reviewed, int maxChars) {
		String text = Stream.concat(reviewed.stream().filter(f -> !isTest(f)), reviewed.stream().filter(JevRanker::isTest))
				.map(JevRanker::fileText)
				.collect(Collectors.joining("\n\n"));
		return text.length() <= maxChars ? text : text.substring(0, maxChars);
	}

	private static String fileText(FileDiff file) {
		String lines = file.hunks().stream()
				.flatMap(h -> h.lines().stream())
				.map(l -> switch (l) {
					case DiffLine.Added a -> "+ " + a.text();
					case DiffLine.Removed r -> "- " + r.text();
					case DiffLine.Context c -> "  " + c.text();
				})
				.collect(Collectors.joining("\n"));
		return "File: " + file.path() + "\n" + lines;
	}

	private static boolean isTest(FileDiff file) {
		return file.path().contains("/src/test/") || file.path().startsWith("src/test/");
	}
}
