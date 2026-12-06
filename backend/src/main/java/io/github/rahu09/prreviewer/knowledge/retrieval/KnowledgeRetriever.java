package io.github.rahu09.prreviewer.knowledge.retrieval;

import io.github.rahu09.prreviewer.context.DiffLine;
import io.github.rahu09.prreviewer.context.FileDiff;
import io.github.rahu09.prreviewer.knowledge.Embedder;
import io.github.rahu09.prreviewer.knowledge.KnowledgeProperties;
import io.github.rahu09.prreviewer.knowledge.index.GuidelineChunkRepository;
import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Vector search over one repo's guideline index. The query text is built from the change itself: one query per
 * changed file (file name + its added lines, bounded), because MiniLM reads only ~256 word pieces and a single query
 * for a multi-file diff would only "see" the first file. Each chunk keeps its best similarity over all queries.
 * Changed test files are left out when production files changed: on the dev fixtures they only pulled in more
 * generic matches (tuning table in docs/chunks/08-guideline-rag.md).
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
	private final int candidates;

	public KnowledgeRetriever(Embedder embedder, GuidelineChunkRepository repository, KnowledgeProperties properties) {
		this.embedder = embedder;
		this.repository = repository;
		this.candidates = properties.candidates();
	}

	/** The top candidates for the queries, best first, never outside {@code repo} + {@code indexVersion}. */
	public List<RetrievedChunk> candidates(String repo, String indexVersion, List<String> queries) {
		BinaryOperator<RetrievedChunk> best = (x, y) -> x.similarity() >= y.similarity() ? x : y;
		return perQuery(repo, indexVersion, queries).stream()
				.flatMap(List::stream)
				.collect(Collectors.toMap(RetrievedChunk::id, Function.identity(), best))
				.values().stream()
				.sorted(Comparator.comparingDouble(RetrievedChunk::similarity).reversed().thenComparing(RetrievedChunk::id, Comparator.comparing(UUID::toString)))
				.limit(candidates)
				.toList();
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
	 * One query per changed production file, at most {@link #MAX_QUERIES}; test files only when nothing else changed
	 * (tests repeat what the code does and pulled in generic matches during tuning). Imports and brace-only lines are
	 * dropped, and camelCase is split into words ({@code findLatestByCustomer} becomes {@code find Latest By Customer}).
	 */
	public static List<String> buildQueries(List<FileDiff> files) {
		List<FileDiff> production = files.stream().filter(f -> !isTest(f)).toList();
		return (production.isEmpty() ? files : production).stream()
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

	private static boolean isTest(FileDiff file) {
		return file.path().contains("/src/test/") || file.path().startsWith("src/test/");
	}
}
