package io.github.rahu09.prreviewer.knowledge.jev;

/**
 * A Jev call failed for good (after any retries). {@code status} is the HTTP status, or 0 when there was no response
 * (timeout, connection refused, unreadable body). The message never contains the API key.
 */
public class JevException extends RuntimeException {

	private final int status;

	public JevException(String message, int status, Throwable cause) {
		super(message, cause);
		this.status = status;
	}

	public int status() {
		return status;
	}
}
