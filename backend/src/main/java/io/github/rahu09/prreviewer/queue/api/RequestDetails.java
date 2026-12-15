package io.github.rahu09.prreviewer.queue.api;

import io.github.rahu09.prreviewer.queue.RequestStatus;
import io.github.rahu09.prreviewer.queue.ReviewRequest;
import java.time.Instant;
import java.util.UUID;

/** What an operator needs to see of a request; the fencing token stays internal. */
public record RequestDetails(UUID id, String repo, int prNumber, String headSha, RequestStatus status, int attempts,
		Instant nextAttemptAt, String lastError, UUID latestRunId, Instant createdAt, Instant updatedAt) {

	static RequestDetails of(ReviewRequest r) {
		return new RequestDetails(r.id(), r.repo(), r.prNumber(), r.headSha(), r.status(), r.attempts(), r.nextAttemptAt(),
				r.lastError(), r.latestRunId(), r.createdAt(), r.updatedAt());
	}
}
