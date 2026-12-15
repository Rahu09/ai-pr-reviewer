package io.github.rahu09.prreviewer.queue;

import io.github.rahu09.prreviewer.github.GitHubSnapshotProvider;
import io.github.rahu09.prreviewer.publishing.PublishOutcome;
import io.github.rahu09.prreviewer.publishing.PublishOutcome.AlreadyPosted;
import io.github.rahu09.prreviewer.publishing.PublishOutcome.Posted;
import io.github.rahu09.prreviewer.publishing.PublishOutcome.Superseded;
import io.github.rahu09.prreviewer.publishing.ReviewPublisher;
import io.github.rahu09.prreviewer.queue.failure.FailureClassifier;
import io.github.rahu09.prreviewer.queue.failure.PermanentReviewException;
import io.github.rahu09.prreviewer.queue.failure.RetryableReviewException;
import io.github.rahu09.prreviewer.review.ReviewLimits;
import io.github.rahu09.prreviewer.review.ReviewOrchestrator;
import io.github.rahu09.prreviewer.review.ReviewSnapshot;
import io.github.rahu09.prreviewer.review.ReviewSupersededException;
import io.github.rahu09.prreviewer.review.model.RunStatus;
import io.github.rahu09.prreviewer.review.run.ReviewRun;
import io.github.rahu09.prreviewer.review.run.ReviewRunRepository;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Takes due requests from the queue and reviews them, a few at a time, each on its own virtual thread (ADR-0021).
 *
 * <p>Processing is at-least-once, so every step is safe to repeat: the publisher finds its own marker, a finished run is
 * published instead of generated again, and every write is fenced by the claim. A worker whose claim was taken over
 * (its lease expired, or it was released at shutdown) changes nothing any more.
 */
public class ReviewWorker implements SmartLifecycle {

	private static final Logger log = LoggerFactory.getLogger(ReviewWorker.class);

	/** Our claim is gone, so another attempt owns the request: stop quietly. */
	private static final class ClaimLostException extends RuntimeException {
		ClaimLostException() {
			super("the claim was taken over by another attempt");
		}
	}

	private final ReviewRequestRepository requests;
	private final ReviewRunRepository runs;
	private final ReviewOrchestrator orchestrator;
	private final GitHubSnapshotProvider snapshots;
	private final ReviewPublisher publisher;
	private final QueueProperties properties;
	private final int dailyCap;

	private final Semaphore slots;
	private final Map<UUID, ReviewRequest> inFlight = new ConcurrentHashMap<>();
	// Both guarded by "this": once stop() has had the lock, no poll can claim any more.
	private boolean running;
	private ExecutorService executor;

	public ReviewWorker(ReviewRequestRepository requests, ReviewRunRepository runs, ReviewOrchestrator orchestrator,
			GitHubSnapshotProvider snapshots, ReviewPublisher publisher, QueueProperties properties, ReviewLimits limits) {
		this.requests = requests;
		this.runs = runs;
		this.orchestrator = orchestrator;
		this.snapshots = snapshots;
		this.publisher = publisher;
		this.properties = properties;
		this.dailyCap = limits.maxReviewsPerDay();
		this.slots = new Semaphore(properties.maxConcurrent());
	}

	/** Claims as many due requests as there are free slots. Never waits for a review. */
	@Scheduled(fixedDelayString = "${reviewer.queue.poll-interval:1s}")
	public synchronized void poll() {
		if (!running) {
			return;
		}
		int recovered = requests.recoverExpired(properties.lease(), properties.maxAttempts());
		if (recovered > 0) {
			log.warn("{} request(s) had an expired lease and were taken back", recovered);
		}
		while (slots.tryAcquire()) {
			Optional<ReviewRequest> claimed = claimOrFreeSlot();
			if (claimed.isEmpty()) {
				return;
			}
			ReviewRequest request = claimed.get();
			inFlight.put(request.claimId(), request);
			executor.execute(() -> {
				try {
					process(request);
				}
				finally {
					inFlight.remove(request.claimId());
					slots.release();
				}
			});
		}
	}

	private Optional<ReviewRequest> claimOrFreeSlot() {
		Optional<ReviewRequest> claimed = Optional.empty();
		try {
			claimed = requests.claimNext(dailyCap);
			return claimed;
		}
		finally {
			if (claimed.isEmpty()) {
				slots.release();
			}
		}
	}

	void process(ReviewRequest request) {
		log.info("Request {}: attempt {} for {}#{} at {}", request.id(), request.attempts(), request.repo(), request.prNumber(), request.headSha());
		try {
			UUID runId = finishedRun(request).orElseGet(() -> review(request));
			if (!requests.stillHeld(request)) { // the last look before the external side effect
				throw new ClaimLostException();
			}
			finish(request, publisher.publish(runId));
		}
		catch (ReviewSupersededException e) {
			logWrite(request, "superseded: " + e.getMessage(), requests.finish(request, RequestStatus.SUPERSEDED, e.getMessage()));
		}
		catch (ClaimLostException e) {
			log.warn("Request {}: stopping, {}", request.id(), e.getMessage());
		}
		catch (Throwable e) { // Throwable: an Error must end up in last_error too, not only in a thread's stack trace
			recordFailure(request, e);
		}
	}

	/** A run an earlier attempt already generated: publishing is all that is left, so the model is not paid twice. */
	private Optional<UUID> finishedRun(ReviewRequest request) {
		return Optional.ofNullable(request.latestRunId())
				.flatMap(runs::findRun)
				.filter(run -> run.status() == RunStatus.SUCCEEDED)
				.map(ReviewRun::id);
	}

	private UUID review(ReviewRequest request) {
		return orchestrator.reviewRequested(request.id(), request.repo(), request.prNumber(), () -> fetch(request), runId -> {
			if (!requests.attachRun(request, runId)) {
				throw new ClaimLostException();
			}
		}).runId();
	}

	/** The snapshot is taken at the PR's CURRENT head. If that is not the requested commit, its own request reviews it. */
	private ReviewSnapshot fetch(ReviewRequest request) {
		String[] ownerAndName = request.repo().split("/", 2);
		ReviewSnapshot snapshot = snapshots.fetch(ownerAndName[0], ownerAndName[1], request.prNumber());
		if (!snapshot.headSha().equals(request.headSha())) {
			throw new ReviewSupersededException("head moved from %s to %s".formatted(request.headSha(), snapshot.headSha()));
		}
		return snapshot;
	}

	private void finish(ReviewRequest request, PublishOutcome outcome) {
		boolean changed = switch (outcome) {
			case Posted _, AlreadyPosted _ -> requests.finish(request, RequestStatus.SUCCEEDED, null);
			case Superseded(String reason) -> requests.finish(request, RequestStatus.SUPERSEDED, reason);
		};
		logWrite(request, outcome.toString(), changed);
	}

	private void recordFailure(ReviewRequest request, Throwable failure) {
		try {
			switch (FailureClassifier.classify(failure)) {
				case RetryableReviewException e when request.attempts() < properties.maxAttempts() -> {
					Duration delay = properties.backoffAfter(request.attempts());
					logWrite(request, "attempt %d failed, next one in %s: %s".formatted(request.attempts(), delay, e.getMessage()),
							requests.retryLater(request, delay, e.getMessage()));
				}
				case RetryableReviewException e -> fail(request, "gave up after " + request.attempts() + " attempts: " + e.getMessage(), failure);
				case PermanentReviewException e -> fail(request, e.getMessage(), failure);
			}
		}
		catch (RuntimeException e) {
			// The database refused the write. The request stays RUNNING, and lease recovery takes it back.
			log.error("Request {}: could not record the failure '{}'", request.id(), failure, e);
		}
	}

	private void fail(ReviewRequest request, String error, Throwable cause) {
		log.error("Request {} failed for good", request.id(), cause);
		logWrite(request, "FAILED: " + error, requests.finish(request, RequestStatus.FAILED, error));
	}

	private static void logWrite(ReviewRequest request, String what, boolean changed) {
		if (changed) {
			log.info("Request {}: {}", request.id(), what);
		}
		else {
			log.warn("Request {}: write dropped, claim {} is no longer ours ({})", request.id(), request.claimId(), what);
		}
	}

	@Override
	public synchronized void start() {
		executor = Executors.newVirtualThreadPerTaskExecutor(); // here, not in a field: Spring may restart a stopped bean
		running = true;
	}

	/**
	 * Stops claiming, gives the reviews in flight the grace period, then hands the rest back without costing them an
	 * attempt. They are released BEFORE they are interrupted: an interrupted review then no longer holds a claim, so it
	 * cannot record its interruption as a failure.
	 */
	@Override
	public void stop() {
		ExecutorService executor;
		synchronized (this) {
			running = false;
			executor = this.executor;
		}
		executor.shutdown();
		try {
			if (!executor.awaitTermination(properties.shutdownGrace().toMillis(), TimeUnit.MILLISECONDS)) {
				inFlight.values().forEach(r -> logWrite(r, "released at shutdown", requests.release(r)));
			}
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		finally {
			executor.shutdownNow();
		}
	}

	@Override
	public synchronized boolean isRunning() {
		return running;
	}
}
