package io.github.rahu09.prreviewer.queue;

import java.util.Optional;
import java.util.UUID;

/** The queue's storage. Intake calls {@link #supersedeOlder} and {@link #enqueue} inside the webhook's transaction. */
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
	 * @return empty when nothing is due, or when the database refused a second {@code RUNNING} request for a PR
	 */
	Optional<ReviewRequest> claimNext();

	Optional<ReviewRequest> find(UUID id);
}
