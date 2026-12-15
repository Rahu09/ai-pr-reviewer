package io.github.rahu09.prreviewer.review;

/** The model gave no usable review. {@code kind} says why, which decides whether trying again can help (Chunk 13). */
public class ReviewGenerationException extends RuntimeException {

	public enum Kind {
		/** The provider answered with an error; see {@link #status()}. */
		HTTP_STATUS,
		/** Timeout or connection failure. */
		NO_RESPONSE,
		/** The model answered, but not in our format, even after the generator's own second try. */
		MALFORMED_OUTPUT,
		UNKNOWN
	}

	private final Kind kind;
	private final int status;

	public ReviewGenerationException(String message, Throwable cause) {
		this(message, Kind.UNKNOWN, 0, cause);
	}

	public ReviewGenerationException(String message, Kind kind, int status, Throwable cause) {
		super(message, cause);
		this.kind = kind;
		this.status = status;
	}

	public Kind kind() {
		return kind;
	}

	/** The provider's HTTP status, or 0 when the kind is not {@code HTTP_STATUS}. */
	public int status() {
		return status;
	}
}
