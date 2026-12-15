package io.github.rahu09.prreviewer.queue.failure;

/** Trying again later can help: the other side was busy, down or unreachable. */
public final class RetryableReviewException extends ReviewException {

	public RetryableReviewException(String message, Throwable cause) {
		super(message, cause);
	}
}
