package io.github.rahu09.prreviewer.queue.failure;

/** A failed attempt, classified. Sealed: the worker's {@code switch} must handle every case, and there are only two. */
public abstract sealed class ReviewException extends RuntimeException permits RetryableReviewException, PermanentReviewException {

	ReviewException(String message, Throwable cause) {
		super(message, cause);
	}
}
