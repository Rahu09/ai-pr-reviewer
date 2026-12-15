package io.github.rahu09.prreviewer.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.rahu09.prreviewer.knowledge.EvidenceSelector;
import io.github.rahu09.prreviewer.knowledge.TestKnowledge;
import io.github.rahu09.prreviewer.publishing.FindingValidator;
import io.github.rahu09.prreviewer.review.model.CandidateFindings;
import io.github.rahu09.prreviewer.review.model.GenerationResult;
import io.github.rahu09.prreviewer.review.model.GeneratorIdentity;
import io.github.rahu09.prreviewer.review.model.RunSource;
import io.github.rahu09.prreviewer.review.run.InMemoryReviewRunRepository;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The queue key and the publish marker must agree on "same review", and every setting that changes a review must change it. */
class ConfigVersionTest {

	private static final GeneratorIdentity GEMINI = new GeneratorIdentity("google-genai", "gemini-3.8-flash", "review-v4");
	private static final ReviewConfig CONFIG = new ReviewConfig(10, 400, 5, 60_000, RetrievalMode.JEV);
	private static final ReviewLimits LIMITS = new ReviewLimits(10, 400, 5, 50, 60_000);

	@Test
	void theSameSettingsGiveTheSameShortVersion() {
		String version = ConfigVersion.of(GEMINI, CONFIG);

		assertThat(version).matches("[0-9a-f]{12}").isEqualTo(ConfigVersion.of(GEMINI, new ReviewConfig(10, 400, 5, 60_000, RetrievalMode.JEV)));
	}

	@Test
	void promptProviderModelLimitsAndRetrievalModeEachChangeIt() {
		String base = ConfigVersion.of(GEMINI, CONFIG);

		assertThat(List.of(
				ConfigVersion.of(new GeneratorIdentity("google-genai", "gemini-3.8-flash", "review-v5"), CONFIG),
				ConfigVersion.of(new GeneratorIdentity("openai", "gemini-3.8-flash", "review-v4"), CONFIG),
				ConfigVersion.of(new GeneratorIdentity("google-genai", "gemini-3.9-pro", "review-v4"), CONFIG),
				ConfigVersion.of(GEMINI, new ReviewConfig(11, 400, 5, 60_000, RetrievalMode.JEV)),
				ConfigVersion.of(GEMINI, new ReviewConfig(10, 401, 5, 60_000, RetrievalMode.JEV)),
				ConfigVersion.of(GEMINI, new ReviewConfig(10, 400, 4, 60_000, RetrievalMode.JEV)),
				ConfigVersion.of(GEMINI, new ReviewConfig(10, 400, 5, 59_999, RetrievalMode.JEV)),
				ConfigVersion.of(GEMINI, new ReviewConfig(10, 400, 5, 60_000, RetrievalMode.SIMILARITY))))
				.doesNotContain(base)
				.doesNotHaveDuplicates();
	}

	@Test
	void theCanonicalStringNamesEveryField() {
		assertThat(ConfigVersion.canonical(GEMINI, CONFIG)).isEqualTo(
				"prompt=review-v4|provider=google-genai|model=gemini-3.8-flash|maxJavaFiles=10|maxChangedLines=400|maxInlineFindings=5|maxPromptChars=60000|retrieval=JEV");
	}

	@Test
	void aRunStartedWithTheDefaultsCarriesTheVersionIntakeKeysTheRequestWith() {
		ReviewGenerator generator = new ReviewGenerator() {
			@Override
			public GenerationResult generate(String annotatedDiff, io.github.rahu09.prreviewer.knowledge.model.EvidenceSet evidence) {
				return new GenerationResult(new CandidateFindings(null), "google-genai", "gemini-3.8-flash-001", "review-v4", 1, 1);
			}

			@Override
			public GeneratorIdentity identity() {
				return GEMINI;
			}
		};
		var runs = new InMemoryReviewRunRepository();
		var orchestrator = new ReviewOrchestrator(generator, new FindingValidator(), LIMITS, runs, EvidenceSelector.none(), TestKnowledge.PROPERTIES);
		var settings = new ReviewSettings(LIMITS, TestKnowledge.PROPERTIES, generator);
		var snapshot = new ReviewSnapshot("Rahu09/order-service-demo", 1, "base", "head", """
				diff --git a/A.java b/A.java
				--- a/A.java
				+++ b/A.java
				@@ -1,1 +1,2 @@
				 class A {
				+  int x;
				""", java.util.Map.of());

		orchestrator.review(snapshot, RunSource.PR, null);

		assertThat(runs.started).singleElement().satisfies(start -> assertThat(start.configVersion()).isEqualTo(settings.configVersion()));
	}
}
