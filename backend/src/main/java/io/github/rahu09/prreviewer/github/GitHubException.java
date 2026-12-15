package io.github.rahu09.prreviewer.github;

import org.springframework.core.NestedExceptionUtils;

/**
 * A GitHub call failed. {@code status} is the HTTP status, or 0 when there was none; {@code kind} tells the two reasons
 * for "none" apart, because a missing key never fixes itself and a network error often does.
 */
public class GitHubException extends RuntimeException {

	public enum Kind {
		HTTP_STATUS,
		/** 429, or a 403 that GitHub marks as a rate limit: the same status as "no permission", but it passes. */
		RATE_LIMITED,
		/** Timeout, connection failure or an unreadable answer. */
		NO_RESPONSE,
		/** Our setup is wrong (missing key, App not installed). */
		CONFIGURATION
	}

	private final Kind kind;
	private final int status;

	public GitHubException(String message, int status, Throwable cause) {
		this(message, Kind.HTTP_STATUS, status, cause);
	}

	private GitHubException(String message, Kind kind, int status, Throwable cause) {
		super(message, cause);
		this.kind = kind;
		this.status = status;
	}

	public static GitHubException configuration(String message, Throwable cause) {
		return new GitHubException(message, Kind.CONFIGURATION, 0, cause);
	}

	/** Names the root cause in the message, because the message is what ends up in {@code last_error}. */
	public static GitHubException noResponse(String message, Throwable cause) {
		Throwable root = cause == null ? null : NestedExceptionUtils.getMostSpecificCause(cause);
		String why = root == null ? "" : " (" + root.getClass().getSimpleName() + ": " + root.getMessage() + ")";
		return new GitHubException(message + why, Kind.NO_RESPONSE, 0, cause);
	}

	public static GitHubException rateLimited(String message, int status, Throwable cause) {
		return new GitHubException(message, Kind.RATE_LIMITED, status, cause);
	}

	public Kind kind() {
		return kind;
	}

	public int status() {
		return status;
	}
}
