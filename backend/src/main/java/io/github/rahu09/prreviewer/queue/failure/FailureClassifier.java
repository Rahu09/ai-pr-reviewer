package io.github.rahu09.prreviewer.queue.failure;

import io.github.rahu09.prreviewer.github.GitHubException;
import io.github.rahu09.prreviewer.review.ReviewGenerationException;
import java.io.IOException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * Decides whether another attempt can help. Walks the cause chain and lets the first exception it knows decide.
 * Anything unknown is permanent: it is most likely our own bug, and repeating it would only pay for the model again.
 */
public final class FailureClassifier {

	private FailureClassifier() {
	}

	public static ReviewException classify(Throwable failure) {
		// A loop, not a stream: it follows a linked chain and stops at the first known type.
		for (Throwable t = failure; t != null; t = t.getCause()) {
			switch (t) {
				case ReviewException known -> {
					return known;
				}
				case GitHubException e -> {
					return result(retryable(e), failure);
				}
				case ReviewGenerationException e -> {
					return result(retryable(e), failure);
				}
				case TransientDataAccessException _, DataAccessResourceFailureException _, CannotCreateTransactionException _, IOException _ -> {
					return result(true, failure);
				}
				default -> { }
			}
		}
		return result(false, failure);
	}

	private static boolean retryable(GitHubException e) {
		return switch (e.kind()) {
			case RATE_LIMITED, NO_RESPONSE -> true;
			case CONFIGURATION -> false;
			case HTTP_STATUS -> retryable(e.status());
		};
	}

	private static boolean retryable(ReviewGenerationException e) {
		return switch (e.kind()) {
			case NO_RESPONSE -> true;
			case MALFORMED_OUTPUT, UNKNOWN -> false;
			case HTTP_STATUS -> retryable(e.status());
		};
	}

	/** 408 timeout, 429 rate limit, 5xx (529 = overloaded): the other side may recover. Other statuses will not change. */
	private static boolean retryable(int status) {
		return switch (status) {
			case 408, 429 -> true;
			default -> status >= 500;
		};
	}

	private static ReviewException result(boolean retryable, Throwable failure) {
		String message = failure.getClass().getSimpleName() + ": " + failure.getMessage();
		return retryable ? new RetryableReviewException(message, failure) : new PermanentReviewException(message, failure);
	}
}
