package io.github.rahu09.prreviewer.queue;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** One row of {@code review_requests}. Nullable fields are null until the first claim or the first error. */
public record ReviewRequest(
		UUID id,
		String repo,
		int prNumber,
		String headSha,
		String configVersion,
		RequestStatus status,
		int attempts,
		Instant nextAttemptAt,
		Instant lockedAt,
		UUID claimId,
		Instant firstClaimedAt,
		String lastError,
		UUID latestRunId,
		Instant createdAt,
		Instant updatedAt) {

	public ReviewRequest {
		Objects.requireNonNull(id, "id");
		Objects.requireNonNull(repo, "repo");
		Objects.requireNonNull(headSha, "headSha");
		Objects.requireNonNull(configVersion, "configVersion");
		Objects.requireNonNull(status, "status");
	}
}
