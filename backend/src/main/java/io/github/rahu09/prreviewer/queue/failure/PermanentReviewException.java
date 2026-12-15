package io.github.rahu09.prreviewer.queue.failure;

/** The same request would fail the same way again: wrong setup, no permission, unusable input or output. */
public final class PermanentReviewException extends ReviewException {

	public PermanentReviewException(String message, Throwable cause) {
		super(message, cause);
	}
}
