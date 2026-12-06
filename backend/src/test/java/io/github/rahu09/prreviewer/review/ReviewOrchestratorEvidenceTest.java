package io.github.rahu09.prreviewer.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.rahu09.prreviewer.knowledge.EvidenceSelector;
import io.github.rahu09.prreviewer.knowledge.TestKnowledge;
import io.github.rahu09.prreviewer.knowledge.model.EvidenceSet;
import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import io.github.rahu09.prreviewer.publishing.FindingValidator;
import io.github.rahu09.prreviewer.publishing.ValidationResult.Publishable;
import io.github.rahu09.prreviewer.publishing.ValidationResult.Suppressed;
import io.github.rahu09.prreviewer.review.fixture.FixtureLoader;
import io.github.rahu09.prreviewer.review.fixture.FixtureProperties;
import io.github.rahu09.prreviewer.review.model.CandidateFinding;
import io.github.rahu09.prreviewer.review.model.CandidateFindings;
import io.github.rahu09.prreviewer.review.model.FailedStage;
import io.github.rahu09.prreviewer.review.model.GenerationResult;
import io.github.rahu09.prreviewer.review.model.RunSource;
import io.github.rahu09.prreviewer.review.run.InMemoryReviewRunRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The engine with guideline evidence: what the model is given, what it may cite, and how retrieval failures are recorded. */
class ReviewOrchestratorEvidenceTest {

	private static final ReviewLimits LIMITS = new ReviewLimits(10, 400, 5, 50, 60_000);
	private static final RetrievedChunk API_03 = new RetrievedChunk(UUID.randomUUID(), "docs/api-conventions.md", "API-03",
			"API-03 Collection endpoints must be paginated", "API-03 Collection endpoints must be paginated\nTake page and size.", 0.52);

	private final FixtureLoader fixtures = new FixtureLoader(new FixtureProperties("../evaluation/datasets"), JsonMapper.builder().build());
	private final InMemoryReviewRunRepository runs = new InMemoryReviewRunRepository();
	private final List<EvidenceSet> evidenceSeen = new ArrayList<>();
	private final List<RetrievalMode> modesAsked = new ArrayList<>();

	/** Retrieval that always selects API-03 as E1, recording which mode it was asked for. */
	private final EvidenceSelector selector = (mode, _, _, _) -> {
		modesAsked.add(mode);
		return mode == RetrievalMode.NONE ? EvidenceSet.none(mode) : EvidenceSet.of(mode, "idx-1", "q", List.of(API_03), List.of(API_03));
	};

	private ReviewOrchestrator orchestrator(EvidenceSelector evidence, List<String> refs) {
		ReviewGenerator generator = (annotated, given) -> {
			evidenceSeen.add(given);
			return new GenerationResult(new CandidateFindings(List.of(new CandidateFinding(idOf(annotated, "List<Order> list()"),
					"GUIDELINE", "Unbounded list", "Returns all orders", "Paginate", "Test", refs))), "fake", "fake-model", "review-v3", 1, 1);
		};
		return new ReviewOrchestrator(generator, new FindingValidator(), LIMITS, runs, evidence, TestKnowledge.PROPERTIES);
	}

	private static String idOf(String annotated, String needle) {
		Matcher m = Pattern.compile("\\[(L\\d+)]\\+.*" + Pattern.quote(needle)).matcher(annotated);
		assertThat(m.find()).isTrue();
		return m.group(1);
	}

	private static ReviewConfig.Override mode(RetrievalMode mode) {
		return new ReviewConfig.Override(null, null, null, null, mode);
	}

	@Test
	void similarityEvidenceReachesTheModelAndACitedRefIsKept() {
		var outcome = orchestrator(selector, List.of("E1"))
				.review(fixtures.load("list-orders-unpaginated").snapshot(), RunSource.FIXTURE, mode(RetrievalMode.SIMILARITY));

		assertThat(evidenceSeen).singleElement().satisfies(e -> assertThat(e.promptText()).contains("[E1] API-03"));
		assertThat(outcome.results()).singleElement().isInstanceOf(Publishable.class);
		assertThat(outcome.evidence().passages()).extracting(p -> p.chunk().ruleId()).containsExactly("API-03");
		assertThat(outcome.config().retrievalMode()).isEqualTo(RetrievalMode.SIMILARITY);
	}

	@Test
	void aFindingCitingEvidenceThatWasNotSuppliedIsSuppressed() {
		var outcome = orchestrator(selector, List.of("E4"))
				.review(fixtures.load("list-orders-unpaginated").snapshot(), RunSource.FIXTURE, mode(RetrievalMode.SIMILARITY));

		assertThat(outcome.results()).singleElement().isInstanceOfSatisfying(Suppressed.class,
				s -> assertThat(s.reason()).contains("unknown evidence ref 'E4'"));
	}

	@Test
	void withoutRetrievalAnyCitedRefIsMadeUp() {
		var outcome = orchestrator(selector, List.of("E1"))
				.review(fixtures.load("list-orders-unpaginated").snapshot(), RunSource.FIXTURE, mode(RetrievalMode.NONE));

		assertThat(evidenceSeen).singleElement().satisfies(e -> assertThat(e.passages()).isEmpty());
		assertThat(outcome.results()).singleElement().isInstanceOf(Suppressed.class);
	}

	@Test
	void theDefaultModeComesFromConfigurationAndARequestCanOverrideIt() {
		orchestrator(selector, List.of()).review(fixtures.load("list-orders-unpaginated").snapshot(), RunSource.FIXTURE, null);
		orchestrator(selector, List.of()).review(fixtures.load("list-orders-unpaginated").snapshot(), RunSource.FIXTURE, mode(RetrievalMode.SIMILARITY));

		assertThat(modesAsked).containsExactly(RetrievalMode.NONE, RetrievalMode.SIMILARITY); // TestKnowledge default is NONE
	}

	@Test
	void aRetrievalFailureIsRecordedAtTheRetrievalStageAndNoModelIsCalled() {
		EvidenceSelector broken = (_, _, _, _) -> {
			throw new IllegalStateException("SIMILARITY retrieval needs an embedding model");
		};

		assertThatThrownBy(() -> orchestrator(broken, List.of())
				.review(fixtures.load("list-orders-unpaginated").snapshot(), RunSource.FIXTURE, mode(RetrievalMode.SIMILARITY)))
				.isInstanceOf(IllegalStateException.class);

		assertThat(evidenceSeen).isEmpty();
		assertThat(runs.failures).singleElement().satisfies(f -> assertThat(f.stage()).isEqualTo(FailedStage.RETRIEVAL));
	}
}
