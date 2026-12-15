package io.github.rahu09.prreviewer.review;

/** Thrown while fetching when the PR has moved past the requested commit: the run ends SUPERSEDED before any LLM call. */
public class ReviewSupersededException extends RuntimeException {

	public ReviewSupersededException(String message) {
		super(message);
	}
}
