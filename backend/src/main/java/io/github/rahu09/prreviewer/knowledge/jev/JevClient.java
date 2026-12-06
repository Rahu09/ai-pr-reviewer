package io.github.rahu09.prreviewer.knowledge.jev;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * One Jev Score call per (change, passage): {@code POST /v1/systemone} with a single question named {@code relevance}.
 * Jev judges relevance only, never whether the code violates the rule (ADR-0007). 429 and 529 ("overloaded") are
 * retried up to {@code maxRetries} times with doubling backoff; everything else (other HTTP errors, timeouts, bad
 * bodies) becomes a {@link JevException} at once, and the ranker falls back to similarity.
 *
 * <p>PR content is untrusted and goes into {@code state.change}. That is acceptable: Jev returns numbers only and has
 * no tools, so the worst an injected comment can do is change which trusted guideline passages are shown.
 */
@Component
public class JevClient implements RelevanceScorer {

	static final String QUESTION = "relevance";
	static final String INSTRUCTIONS = "Rate how useful this guideline passage is for reviewing this code change. "
			+ "Judge relevance only, not whether the code violates it.";
	/** PLAN §7's rubric, level 0 first. Changing it changes what the scores mean: treat it like a prompt version. */
	static final List<String> CRITERIA = List.of(
			"Unrelated to the changed behaviour",
			"Same broad topic, but gives no usable review rule",
			"Contains an applicable rule, but the excerpt alone is incomplete",
			"Contains an explicit rule that directly applies to this change");

	/** Waits between retries; tests pass one that records instead of sleeping. */
	@FunctionalInterface
	interface Sleeper {
		void sleep(Duration duration) throws InterruptedException;
	}

	private final RestClient http;
	private final JevProperties properties;
	private final Sleeper sleeper;

	@Autowired
	public JevClient(RestClient.Builder builder, JevProperties properties) {
		this(builder.requestFactory(requestFactory(properties.timeout())), properties, Thread::sleep);
	}

	/** Tests: the builder is bound to a {@code MockRestServiceServer}, so no request factory is set here. */
	JevClient(RestClient.Builder builder, JevProperties properties, Sleeper sleeper) {
		this.http = builder.baseUrl(properties.baseUrl())
				.defaultHeader(HttpHeaders.USER_AGENT, "ai-pr-reviewer")
				.build();
		this.properties = properties;
		this.sleeper = sleeper;
	}

	private static JdkClientHttpRequestFactory requestFactory(Duration timeout) {
		var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(timeout).build());
		factory.setReadTimeout(timeout);
		return factory;
	}

	@Override
	public Score score(String change, String passage) {
		var body = new JevApi.Request(properties.model(), new JevApi.State(change, passage),
				Map.of(QUESTION, new JevApi.ScoreQuestion("score", INSTRUCTIONS, CRITERIA)));
		// A loop, not recursion or a stream: whether to go round again depends on the status of the last response.
		for (int attempt = 0;; attempt++) {
			try {
				return toScore(http.post()
						.uri("/v1/systemone")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey())
						.contentType(MediaType.APPLICATION_JSON)
						.accept(MediaType.APPLICATION_JSON)
						.body(body)
						.retrieve()
						.body(JevApi.Response.class));
			}
			catch (RestClientResponseException e) {
				int status = e.getStatusCode().value();
				if (!retryable(status) || attempt >= properties.maxRetries()) {
					throw new JevException("Jev returned HTTP %d%s".formatted(status, attempt > 0 ? " after %d retries".formatted(attempt) : ""), status, e);
				}
				pause(properties.backoff().multipliedBy(1L << attempt));
			}
			catch (RestClientException e) {
				// Timeouts and connection failures arrive as ResourceAccessException; unreadable JSON as another RestClientException.
				String why = isTimeout(e) ? "timed out after " + properties.timeout().toMillis() + " ms" : "failed: " + rootMessage(e);
				throw new JevException("Jev call " + why, 0, e);
			}
		}
	}

	/** 429 = rate limited, 529 = overloaded: the two statuses PLAN §7 retries. */
	static boolean retryable(int status) {
		return status == 429 || status == 529;
	}

	private static Score toScore(JevApi.Response response) {
		JevApi.ScoreAnswer answer = response == null || response.answers() == null ? null : response.answers().get(QUESTION);
		if (answer == null || answer.probabilities() == null) {
			throw new JevException("Jev response has no '" + QUESTION + "' score answer", 200, null);
		}
		int inputTokens = response.usage() == null ? 0 : response.usage().inputTokens();
		return new Score(response.model(), answer.score(), answer.confidence(), answer.probabilities(), inputTokens);
	}

	private void pause(Duration delay) {
		try {
			sleeper.sleep(delay);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new JevException("interrupted while backing off", 0, e);
		}
	}

	/** The JDK client reports a read timeout as HttpTimeoutException ("request cancelled"), others as SocketTimeoutException. */
	private static boolean isTimeout(Throwable e) {
		for (Throwable t = e; t != null; t = t.getCause()) {
			if (t instanceof java.net.http.HttpTimeoutException || t instanceof java.net.SocketTimeoutException) {
				return true;
			}
		}
		return false;
	}

	private static String rootMessage(Throwable e) {
		Throwable root = e;
		while (root.getCause() != null) {
			root = root.getCause();
		}
		return root.getClass().getSimpleName() + (root.getMessage() == null ? "" : ": " + root.getMessage());
	}
}
