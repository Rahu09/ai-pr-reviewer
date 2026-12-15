package io.github.rahu09.prreviewer.queue.failure;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.rahu09.prreviewer.github.GitHubException;
import io.github.rahu09.prreviewer.review.ReviewGenerationException;
import io.github.rahu09.prreviewer.review.ReviewGenerationException.Kind;
import java.net.SocketTimeoutException;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;

class FailureClassifierTest {

	@ParameterizedTest
	@ValueSource(ints = { 408, 429, 500, 502, 503, 504, 529 })
	void theOtherSideMayRecoverSoTheseAreRetried(int status) {
		assertThat(FailureClassifier.classify(new GitHubException("x", status, null))).isInstanceOf(RetryableReviewException.class);
		assertThat(FailureClassifier.classify(new ReviewGenerationException("x", Kind.HTTP_STATUS, status, null))).isInstanceOf(RetryableReviewException.class);
	}

	@ParameterizedTest
	@ValueSource(ints = { 400, 401, 403, 404, 422 })
	void theSameRequestWouldBeRefusedAgainSoTheseFailAtOnce(int status) {
		assertThat(FailureClassifier.classify(new GitHubException("x", status, null))).isInstanceOf(PermanentReviewException.class);
		assertThat(FailureClassifier.classify(new ReviewGenerationException("x", Kind.HTTP_STATUS, status, null))).isInstanceOf(PermanentReviewException.class);
	}

	static Stream<Throwable> retryable() {
		return Stream.of(
				GitHubException.noResponse("timeout", null),
				GitHubException.rateLimited("rate limit", 403, null),
				new ReviewGenerationException("timeout", Kind.NO_RESPONSE, 0, null),
				new CannotAcquireLockException("database busy"),
				new RuntimeException("wrapped", new RuntimeException(new SocketTimeoutException("read timed out"))));
	}

	@ParameterizedTest
	@MethodSource
	void retryable(Throwable failure) {
		assertThat(FailureClassifier.classify(failure)).isInstanceOf(RetryableReviewException.class).hasCause(failure);
	}

	static Stream<Throwable> permanent() {
		return Stream.of(
				GitHubException.configuration("no key", new java.io.IOException("key file missing")),
				new ReviewGenerationException("bad JSON twice", Kind.MALFORMED_OUTPUT, 0, null),
				new DataIntegrityViolationException("our bug"),
				new NullPointerException("our bug"),
				new OutOfMemoryError("unknown"));
	}

	@ParameterizedTest
	@MethodSource
	void permanent(Throwable failure) {
		assertThat(FailureClassifier.classify(failure)).isInstanceOf(PermanentReviewException.class).hasCause(failure);
	}

	@Test
	void theMessageNamesTheExceptionBecauseItBecomesLastError() {
		assertThat(FailureClassifier.classify(new NullPointerException("x is null"))).hasMessage("NullPointerException: x is null");
	}
}
