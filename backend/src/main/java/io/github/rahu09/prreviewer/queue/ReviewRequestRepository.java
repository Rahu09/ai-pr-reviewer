package io.github.rahu09.prreviewer.queue;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * The queue's storage. Intake calls {@link #supersedeOlder} and {@link #enqueue} inside the webhook's transaction.
 *
 * <p>Methods that take a claimed {@link ReviewRequest} are fenced by its {@code claim_id}: they return false and change
 * nothing once another attempt owns the request.
 */
public interface ReviewRequestRepository {

	/** What one commit of one PR, reviewed with one config version, needs. */
	record NewRequest(String repo, int prNumber, String headSha, String configVersion) {
	}

	/** What {@link #enqueue} did. */
	enum EnqueueResult {
		/** A new {@code QUEUED} request. */
		CREATED,
		/** The request existed as {@code FAILED}, {@code SKIPPED} or {@code SUPERSEDED} and is {@code QUEUED} again, attempts 0. */
		REQUEUED,
		/** The request is already {@code QUEUED}, {@code RUNNING} or {@code SUCCEEDED}: left alone. */
		UNCHANGED
	}

	EnqueueResult enqueue(NewRequest request);

	/** Marks this PR's {@code QUEUED} requests for OTHER head commits {@code SUPERSEDED}. @return how many */
	int supersedeOlder(String repo, int prNumber, String headSha);

	/**
	 * Claims the oldest due {@code QUEUED} request whose PR has nothing {@code RUNNING}: it becomes {@code RUNNING} with a
	 * new {@code claim_id} and one more attempt. Claims are serialised by an advisory lock, and two concurrent callers
	 * never get the same request.
	 *
	 * <p>Once {@code dailyCap} requests were claimed for the first time today (UTC), due requests that never ran become
	 * {@code SKIPPED} instead. Retries and recovered requests already have their slot.
	 *
	 * @return empty when nothing is due, or when the database refused a second {@code RUNNING} request for a PR
	 */
	Optional<ReviewRequest> claimNext(int dailyCap);

	boolean stillHeld(ReviewRequest claim);

	/** Points the request at the run this attempt started. */
	boolean attachRun(ReviewRequest claim, UUID runId);

	/** Ends the attempt with {@code SUCCEEDED}, {@code SUPERSEDED} or {@code FAILED}; {@code reason} may be null. */
	boolean finish(ReviewRequest claim, RequestStatus status, String reason);

	/** Back to {@code QUEUED} after {@code delay}, or {@code SUPERSEDED} if the PR has a newer request waiting. */
	boolean retryLater(ReviewRequest claim, Duration delay, String error);

	/** Hands an unfinished request back at shutdown, as if this attempt never happened. */
	boolean release(ReviewRequest claim);

	/**
	 * Takes back {@code RUNNING} requests whose worker died (or is too slow): {@code SUPERSEDED} if newer work is waiting,
	 * {@code FAILED} if that was the last attempt, otherwise {@code QUEUED}. @return how many
	 */
	int recoverExpired(Duration lease, int maxAttempts);

	/** Gives a {@code FAILED} request a fresh start. @return false if it is not {@code FAILED} */
	boolean requeueFailed(UUID id);

	Optional<ReviewRequest> find(UUID id);
}
