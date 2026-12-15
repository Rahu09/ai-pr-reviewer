package io.github.rahu09.prreviewer.review;

import io.github.rahu09.prreviewer.context.DiffParser;
import io.github.rahu09.prreviewer.context.FileDiff;
import io.github.rahu09.prreviewer.context.budget.ContextBudget;
import io.github.rahu09.prreviewer.context.location.AnnotatedDiff;
import io.github.rahu09.prreviewer.knowledge.EvidenceSelector;
import io.github.rahu09.prreviewer.knowledge.KnowledgeProperties;
import io.github.rahu09.prreviewer.knowledge.model.EvidenceSet;
import io.github.rahu09.prreviewer.publishing.FindingValidator;
import io.github.rahu09.prreviewer.publishing.ValidationResult;
import io.github.rahu09.prreviewer.review.model.FailedStage;
import io.github.rahu09.prreviewer.review.model.GenerationResult;
import io.github.rahu09.prreviewer.review.model.RunSource;
import io.github.rahu09.prreviewer.review.run.ReviewRunRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * The engine: snapshot → parse diff → budget → annotate with location IDs → guideline retrieval (Chunk 8) → LLM →
 * validate, and every run is
 * recorded (Chunk 5). The dry-run API and the queue worker run the very same pipeline, so evaluation measures the
 * real thing.
 */
@Service
public class ReviewOrchestrator {

	private static final Logger log = LoggerFactory.getLogger(ReviewOrchestrator.class);

	private final ReviewGenerator generator;
	private final FindingValidator validator;
	private final ReviewLimits limits;
	private final ReviewRunRepository runs;
	private final EvidenceSelector guidelines;
	private final KnowledgeProperties knowledge;
	private static final String UNKNOWN_SHA = "unknown";

	private final Clock clock = Clock.systemUTC();

	public ReviewOrchestrator(ReviewGenerator generator, FindingValidator validator, ReviewLimits limits, ReviewRunRepository runs,
			EvidenceSelector guidelines, KnowledgeProperties knowledge) {
		this.generator = generator;
		this.validator = validator;
		this.limits = limits;
		this.runs = runs;
		this.guidelines = guidelines;
		this.knowledge = knowledge;
	}

	/**
	 * Runs one review and records it. If a stage throws, the run is stored as {@code FAILED} with that stage and the
	 * original exception is rethrown, so callers still see the real failure (HTTP 400/502 in the dry-run API).
	 *
	 * @throws io.github.rahu09.prreviewer.context.DiffParseException if the diff is not trustworthy
	 * @throws ReviewGenerationException if the provider fails
	 */
	public ReviewOutcome review(ReviewSnapshot snapshot, RunSource source, ReviewConfig.Override override) {
		return run(source, null, snapshot.repo(), snapshot.prNumber(), snapshot.baseSha(), snapshot.headSha(), () -> snapshot, override, _ -> { });
	}

	/**
	 * Like {@link #review(ReviewSnapshot, RunSource, ReviewConfig.Override)}, but the snapshot is fetched inside the
	 * recorded run (a PR from GitHub), so a failing fetch is also a {@code FAILED} run, with stage {@code FETCH}.
	 * The SHAs are only known after the fetch and are filled in then.
	 */
	public ReviewOutcome reviewFetched(RunSource source, String repo, int prNumber, Supplier<ReviewSnapshot> fetch, ReviewConfig.Override override) {
		return run(source, null, repo, prNumber, UNKNOWN_SHA, UNKNOWN_SHA, fetch, override, _ -> { });
	}

	/**
	 * Reviews a PR for a queued request (Chunk 13), with the default settings. {@code onStarted} gets the run id before
	 * anything is fetched, so the request can point at its run even if the process dies later. If {@code fetch} throws
	 * {@link ReviewSupersededException}, the run ends {@code SUPERSEDED} and no model is called.
	 */
	public ReviewOutcome reviewRequested(UUID requestId, String repo, int prNumber, Supplier<ReviewSnapshot> fetch, Consumer<UUID> onStarted) {
		return run(RunSource.PR, requestId, repo, prNumber, UNKNOWN_SHA, UNKNOWN_SHA, fetch, null, onStarted);
	}

	private ReviewOutcome run(RunSource source, UUID requestId, String repo, int prNumber, String baseSha, String headSha,
			Supplier<ReviewSnapshot> fetch, ReviewConfig.Override override, Consumer<UUID> onStarted) {
		ReviewConfig defaults = ReviewConfig.from(limits, knowledge.mode());
		ReviewConfig config = override == null ? defaults : override.applyTo(defaults);
		Instant started = clock.instant();
		UUID runId = runs.start(new ReviewRunRepository.RunStart(source, requestId, repo, prNumber, baseSha, headSha, config,
				ConfigVersion.of(generator.identity(), config), started));

		FailedStage stage = FailedStage.FETCH;
		ReviewOutcome outcome;
		long generationMs = 0;
		try {
			onStarted.accept(runId);
			final ReviewSnapshot snapshot = fetch.get();
			if (UNKNOWN_SHA.equals(headSha)) {
				runs.attachSnapshot(runId, snapshot.baseSha(), snapshot.headSha());
			}
			stage = FailedStage.PARSING;
			var parsed = DiffParser.parse(snapshot.diff());
			ContextBudget.Selection selection = config.budget().select(parsed);
			AnnotatedDiff annotated = AnnotatedDiff.of(selection.reviewed());
			List<String> reviewedPaths = selection.reviewed().stream().map(FileDiff::path).toList();

			if (annotated.locations().isEmpty()) {
				// Nothing the model could comment on: skip the paid call. An empty review is a valid outcome (PLAN §6 rule 4).
				log.info("Nothing to review in {}#{} ({} files skipped)", snapshot.repo(), snapshot.prNumber(), selection.skipped().size());
				outcome = new ReviewOutcome(runId, config, reviewedPaths, selection.skipped(), 0, GenerationResult.notCalled(), List.of(),
						EvidenceSet.none(config.retrievalMode()));
			}
			else {
				stage = FailedStage.RETRIEVAL;
				EvidenceSet evidence = guidelines.select(config.retrievalMode(), source, snapshot, selection.reviewed());

				stage = FailedStage.GENERATION;
				Instant generationStart = clock.instant();
				GenerationResult generation = generator.generate(annotated.text(), evidence);
				generationMs = Duration.between(generationStart, clock.instant()).toMillis();

				stage = FailedStage.VALIDATION;
				List<ValidationResult> results = validator.validate(generation.findings().findings(), annotated.locations(),
						config.maxInlineFindings(), evidence.ids(), evidence.severities());
				outcome = new ReviewOutcome(runId, config, reviewedPaths, selection.skipped(), annotated.locations().size(), generation,
						results, evidence);
			}
		}
		catch (ReviewSupersededException e) {
			runs.markSuperseded(runId);
			throw e;
		}
		catch (RuntimeException e) {
			recordFailure(runId, stage, e, started);
			throw e;
		}

		try {
			Instant finished = clock.instant();
			runs.complete(runId, outcome, generationMs, Duration.between(started, finished).toMillis(), finished);
		}
		catch (RuntimeException e) {
			recordFailure(runId, FailedStage.PERSISTENCE, e, started);
			throw e;
		}
		return outcome;
	}

	// Best effort: if the database itself is the problem, the original failure must not be hidden by a second one.
	private void recordFailure(UUID runId, FailedStage stage, RuntimeException cause, Instant started) {
		try {
			Instant finished = clock.instant();
			runs.fail(runId, stage, cause.getClass().getSimpleName() + ": " + cause.getMessage(),
					Duration.between(started, finished).toMillis(), finished);
		}
		catch (RuntimeException recordingFailed) {
			log.error("Could not record failure of run {} at {}", runId, stage, recordingFailed);
		}
	}
}
