package io.github.rahu09.prreviewer.knowledge.retrieval;

import io.github.rahu09.prreviewer.context.DiffLine;
import io.github.rahu09.prreviewer.context.FileDiff;
import io.github.rahu09.prreviewer.knowledge.Embedder;
import io.github.rahu09.prreviewer.knowledge.KnowledgeProperties;
import io.github.rahu09.prreviewer.knowledge.index.GuidelineChunkRepository;
import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/**
 * Vector search over one repo's guideline index. The query text is built from the change itself: one query per
 * changed file (file name + its added lines, bounded), because MiniLM reads only ~256 word pieces and a single query
 * for a multi-file diff would only "see" the first file. Each chunk keeps its best similarity over all queries.
 * Changed test files are left out when production files changed: on the dev fixtures they only pulled in more
 * generic matches (tuning table in docs/chunks/08-guideline-rag.md). ADR-0024 (rejected) can add keyword-matched chunks
 * after the vector ones ({@link KeywordScorer}); off by default ({@code keyword-candidates: 0}).
 */
@Component
public class KnowledgeRetriever {

	/** Roughly what all-MiniLM-L6-v2 reads before truncating; code tokenises into many word pieces. */
	static final int MAX_QUERY_CHARS = 900;
	static final int MAX_QUERIES = 6;

	private static final Pattern NOISE = Pattern.compile("^(import |package |[{}();]*$)");
	private static final Pattern CAMEL = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])");

	private final Embedder embedder;
	private final GuidelineChunkRepository repository;
	private static final BinaryOperator<RetrievedChunk> BEST = (x, y) -> x.similarity() >= y.similarity() ? x : y;
	private static final Comparator<RetrievedChunk> BEST_FIRST = Comparator.comparingDouble(RetrievedChunk::similarity).reversed()
			.thenComparing(RetrievedChunk::id, Comparator.comparing(UUID::toString));

	private final int candidates;
	private final int keywordCandidates;

	public KnowledgeRetriever(Embedder embedder, GuidelineChunkRepository repository, KnowledgeProperties properties) {
		this.embedder = embedder;
		this.repository = repository;
		this.candidates = properties.candidates();
		this.keywordCandidates = properties.keywordCandidates();
	}

	/** The vector candidates only (no keyword additions): what tests and the tuning reports compare against. */
	public List<RetrievedChunk> candidates(String repo, String indexVersion, List<String> queries) {
		return candidates(repo, indexVersion, queries, "");
	}

	/**
	 * The candidates a ranker sees (ADR-0024): the top {@code candidates} by vector similarity, best first, exactly as
	 * before; then up to {@code keywordCandidates} more that match {@code changeText} by keyword (best keyword match
	 * first), each with its best similarity over the queries. Never outside {@code repo} + {@code indexVersion}.
	 */
	public List<RetrievedChunk> candidates(String repo, String indexVersion, List<String> queries, String changeText) {
		if (queries.isEmpty()) {
			return List.of();
		}
		List<float[]> vectors = embedder.embed(queries);
		List<RetrievedChunk> vector = vectors.stream()
				.flatMap(v -> repository.nearest(repo, indexVersion, v, candidates).stream())
				.collect(Collectors.toMap(RetrievedChunk::id, Function.identity(), BEST))
				.values().stream()
				.sorted(BEST_FIRST)
				.limit(candidates)
				.toList();
		if (keywordCandidates == 0 || changeText.isBlank()) {
			return vector;
		}
		Set<UUID> taken = vector.stream().map(RetrievedChunk::id).collect(Collectors.toSet());
		List<UUID> extra = KeywordScorer.top(repository.all(repo, indexVersion), changeText, keywordCandidates, taken).stream()
				.map(RetrievedChunk::id)
				.toList();
		if (extra.isEmpty()) {
			return vector;
		}
		Map<UUID, RetrievedChunk> scored = vectors.stream()
				.flatMap(v -> repository.scored(repo, indexVersion, v, extra).stream())
				.collect(Collectors.toMap(RetrievedChunk::id, Function.identity(), BEST));
		return Stream.concat(vector.stream(), extra.stream().map(scored::get).filter(Objects::nonNull)).toList();
	}

	/** Each query's own nearest chunks, best first, in query order. */
	public List<List<RetrievedChunk>> perQuery(String repo, String indexVersion, List<String> queries) {
		if (queries.isEmpty()) {
			return List.of();
		}
		return embedder.embed(queries).stream()
				.map(v -> repository.nearest(repo, indexVersion, v, candidates))
				.toList();
	}

	/**
	 * The text keyword candidates are matched against: the added lines of the changed production files (test files only
	 * when nothing else changed), without imports, untruncated. Same files as {@link #buildQueries}.
	 */
	public static String keywordText(List<FileDiff> files) {
		return reviewedFiles(files).stream()
				.flatMap(f -> f.hunks().stream())
				.flatMap(h -> h.lines().stream())
				.filter(DiffLine.Added.class::isInstance)
				.map(l -> l.text().strip())
				.filter(t -> !NOISE.matcher(t).find())
				.collect(Collectors.joining("\n"));
	}

	/**
	 * One query per changed production file, at most {@link #MAX_QUERIES}; test files only when nothing else changed
	 * (tests repeat what the code does and pulled in generic matches during tuning). Imports and brace-only lines are
	 * dropped, and camelCase is split into words ({@code findLatestByCustomer} becomes {@code find Latest By Customer}).
	 */
	public static List<String> buildQueries(List<FileDiff> files) {
		return reviewedFiles(files).stream()
				.map(KnowledgeRetriever::queryFor)
				.filter(q -> !q.isBlank())
				.limit(MAX_QUERIES)
				.toList();
	}

	private static String queryFor(FileDiff file) {
		String added = file.hunks().stream()
				.flatMap(h -> h.lines().stream())
				.filter(DiffLine.Added.class::isInstance)
				.map(l -> l.text().strip())
				.filter(t -> !NOISE.matcher(t).find())
				.collect(Collectors.joining("\n"));
		if (added.isBlank()) {
			return "";
		}
		String name = file.path().substring(file.path().lastIndexOf('/') + 1);
		String query = CAMEL.matcher(name + "\n" + added).replaceAll(" ");
		return query.length() <= MAX_QUERY_CHARS ? query : query.substring(0, MAX_QUERY_CHARS);
	}

	private static List<FileDiff> reviewedFiles(List<FileDiff> files) {
		List<FileDiff> production = files.stream().filter(f -> !isTest(f)).toList();
		return production.isEmpty() ? files : production;
	}

	private static boolean isTest(FileDiff file) {
		return file.path().contains("/src/test/") || file.path().startsWith("src/test/");
	}
}
