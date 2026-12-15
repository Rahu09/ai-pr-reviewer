package io.github.rahu09.prreviewer.knowledge.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** ADR-0024: keyword candidates come from a rule's code terms, never from its prose or its rule ID. */
class KeywordScorerTest {

	private static RetrievedChunk rule(String ruleId, String title, String content) {
		return new RetrievedChunk(UUID.nameUUIDFromBytes(ruleId.getBytes()), "docs/x.md", ruleId, ruleId + " " + title, content, 0, null);
	}

	private static final RetrievedChunk BOXED = rule("COD-05", "Compare boxed numbers and strings with equals",
			"`Integer`, `Long` and other boxed numbers are compared with `equals`, never with `==`.");
	private static final RetrievedChunk MONEY = rule("COD-02", "Money is BigDecimal",
			"Prices use `BigDecimal`, compared with `compareTo`, never `double` and never `equals`.");
	private static final RetrievedChunk ITERATE = rule("COD-07", "Never modify a collection while iterating over it",
			"Removing inside a for-each loop throws `ConcurrentModificationException`. Use `removeIf` or `Iterator.remove()`.");
	/** Lots of prose that sounds like the change, but no code terms that match it. */
	private static final RetrievedChunk PROSE = rule("API-06", "Errors are problem details",
			"Every customer limit and order limit error is returned as a problem detail when the limit is exceeded.");
	private static final List<RetrievedChunk> INDEX = List.of(BOXED, MONEY, ITERATE, PROSE);

	@Test
	void aBoxedComparisonFindsTheBoxedRuleFirst() {
		String change = "Integer limit = customer.purchaseLimit();\nif (order.count() == limit) {";

		assertThat(KeywordScorer.top(INDEX, change, 4, Set.of())).extracting(RetrievedChunk::ruleId).first().isEqualTo("COD-05");
	}

	@Test
	void aBigDecimalEqualsFindsTheMoneyRuleFirst() {
		String change = "BigDecimal paid = payment.amount();\nreturn paid.equals(order.total());";

		assertThat(KeywordScorer.top(INDEX, change, 4, Set.of())).extracting(RetrievedChunk::ruleId).first().isEqualTo("COD-02");
	}

	@Test
	void proseWordsInTheRuleBodyDoNotMatch() {
		// "customer", "limit" and "order" appear in API-06's prose, not in any code span or its title.
		assertThat(KeywordScorer.top(INDEX, "customer.limit(order)", 4, Set.of())).isEmpty();
	}

	@Test
	void theRuleIdInTheHeadingIsNotATerm() {
		assertThat(KeywordScorer.ruleTerms(BOXED)).doesNotContain("cod", "05", "cod_05");
		assertThat(KeywordScorer.ruleTerms(BOXED)).contains("integer", "==", "equals", "boxed");
	}

	@Test
	void excludedChunksAndTheLimitAreRespected() {
		String change = "if (a == b && price.equals(total)) items.removeIf(i -> i.empty());";

		var all = KeywordScorer.top(INDEX, change, 4, Set.of());
		var withoutBoxed = KeywordScorer.top(INDEX, change, 4, Set.of(BOXED.id()));

		assertThat(all).extracting(RetrievedChunk::ruleId).containsExactlyInAnyOrder("COD-05", "COD-02", "COD-07");
		assertThat(withoutBoxed).extracting(RetrievedChunk::ruleId).doesNotContain("COD-05");
		assertThat(KeywordScorer.top(INDEX, change, 1, Set.of())).hasSize(1);
		assertThat(KeywordScorer.top(INDEX, change, 0, Set.of())).isEmpty();
	}

	@Test
	void theChoiceIsStableWhenScoresTie() {
		var twinA = rule("ZZZ-01", "Same", "`Optional`");
		var twinB = rule("AAA-01", "Same", "`Optional`");

		assertThat(KeywordScorer.top(List.of(twinA, twinB), "Optional<Order> found", 2, Set.of()))
				.extracting(RetrievedChunk::ruleId).containsExactly("AAA-01", "ZZZ-01");
	}

	@Test
	void stopWordsAndOneLetterNamesAreDropped() {
		assertThat(KeywordScorer.tokens("for (int i = 0; i < n; i++) the x")).containsExactly("int");
	}
}
