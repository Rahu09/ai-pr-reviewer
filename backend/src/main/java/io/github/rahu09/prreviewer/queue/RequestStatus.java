package io.github.rahu09.prreviewer.queue;

/** Life cycle of a review request (ADR-0021). Only {@code QUEUED} rows are ever claimed. */
public enum RequestStatus {
	/** Waiting for a worker; claimable once {@code next_attempt_at} has passed. */
	QUEUED,
	/** Claimed by a worker. At most one per PR, enforced by a partial unique index. */
	RUNNING,
	SUCCEEDED,
	/** Permanent failure or retries used up: the dead letter. A new delivery for the commit requeues it. */
	FAILED,
	/** A newer commit of the same PR was requested first. */
	SUPERSEDED,
	/** Not reviewed on purpose (the daily cap, Chunk 13). */
	SKIPPED
}
