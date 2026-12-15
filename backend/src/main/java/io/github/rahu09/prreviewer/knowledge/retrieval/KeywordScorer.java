package io.github.rahu09.prreviewer.knowledge.retrieval;

import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Keyword candidates (ADR-0024): BM25 between the change's added code and each rule's <em>code terms</em>, which are the
 * words in its backtick spans ({@code `Integer`}, {@code `==`}, {@code `removeIf`}) plus its title. MiniLM compares code
 * with prose and misses rules whose whole point is a code token: on the dev fixtures COD-05 ranked 25th by vector
 * similarity and 1st here. This only adds candidates; the vector ones are untouched (tuning: docs/chunks/10c-candidates.md).
 */
public final class KeywordScorer {

	private static final Pattern TOKEN = Pattern.compile("[A-Za-z_@][A-Za-z0-9_]*|==|!=");
	private static final Pattern CODE_SPAN = Pattern.compile("`([^`]+)`");
	private static final Pattern RULE_ID = Pattern.compile("^[A-Z]{2,5}-\\d+\\s*");
	/** Prose words that also appear in code spans or titles and carry no meaning. */
	private static final Set<String> STOP = Set.of("the", "an", "and", "or", "of", "to", "in", "is", "are", "be", "with",
			"for", "on", "by", "it", "its", "that", "this", "as", "at", "from", "never", "not", "no", "use", "uses", "used",
			"every", "one", "same", "when", "than", "then", "which");
	private static final double K1 = 1.2;
	private static final double B = 0.75;

	private KeywordScorer() {
	}

	/**
	 * The {@code limit} chunks of {@code index} that best match {@code changeText}, skipping {@code exclude}; only chunks
	 * that share at least one term. Best first; ties by rule ID, then ID, so the choice is stable.
	 */
	public static List<RetrievedChunk> top(List<RetrievedChunk> index, String changeText, int limit, Collection<UUID> exclude) {
		if (limit <= 0 || index.isEmpty()) {
			return List.of();
		}
		Set<String> query = new HashSet<>(tokens(changeText));
		Map<RetrievedChunk, List<String>> docs = index.stream().collect(Collectors.toMap(Function.identity(), KeywordScorer::ruleTerms));
		double avgLength = docs.values().stream().mapToInt(List::size).average().orElse(1);
		Map<String, Long> df = docs.values().stream().flatMap(d -> d.stream().distinct())
				.collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
		int n = docs.size();
		record Scored(RetrievedChunk chunk, double score) {
		}
		return docs.entrySet().stream()
				.filter(e -> !exclude.contains(e.getKey().id()))
				.map(e -> new Scored(e.getKey(), bm25(query, e.getValue(), df, n, avgLength)))
				.filter(s -> s.score() > 0)
				.sorted(Comparator.comparingDouble(Scored::score).reversed()
						.thenComparing(s -> s.chunk().ruleId())
						.thenComparing(s -> s.chunk().id().toString()))
				.limit(limit)
				.map(Scored::chunk)
				.toList();
	}

	private static double bm25(Set<String> query, List<String> doc, Map<String, Long> df, int n, double avgLength) {
		Map<String, Long> tf = doc.stream().collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
		return query.stream().filter(tf::containsKey).mapToDouble(t -> {
			double idf = Math.log(1 + (n - df.get(t) + 0.5) / (df.get(t) + 0.5));
			double f = tf.get(t);
			return idf * f * (K1 + 1) / (f + K1 * (1 - B + B * doc.size() / avgLength));
		}).sum();
	}

	/** A rule's code terms: the words in its backtick spans, plus its title without the rule ID. */
	static List<String> ruleTerms(RetrievedChunk chunk) {
		String spans = CODE_SPAN.matcher(chunk.content()).results().map(m -> m.group(1)).collect(Collectors.joining(" "));
		String title = chunk.heading() == null ? "" : RULE_ID.matcher(chunk.heading()).replaceFirst("");
		return tokens(spans + " " + title);
	}

	/** Identifiers, annotations and {@code ==}/{@code !=}, lower-cased; stop words and one-letter names dropped. */
	static List<String> tokens(String text) {
		return TOKEN.matcher(text).results()
				.map(MatchResult::group)
				.map(String::toLowerCase)
				.filter(t -> t.length() >= 2 && !STOP.contains(t))
				.toList();
	}
}
