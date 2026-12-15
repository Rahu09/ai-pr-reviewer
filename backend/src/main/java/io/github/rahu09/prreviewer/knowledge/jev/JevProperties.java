package io.github.rahu09.prreviewer.knowledge.jev;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Jev (TypeSafe) relevance ranking settings, Chunk 9 (PLAN §7, ADR-0007).
 *
 * @param baseUrl        TypeSafe API root
 * @param apiKey         {@code TYPESAFE_API_KEY} from {@code .env}; blank means "not configured", and JEV mode then falls
 *                       back to similarity without calling anything
 * @param model          the model alias to ask for; the response says which version actually answered
 * @param timeout        connect and read timeout of one call
 * @param concurrency    calls in flight at once ({@code Gatherers.mapConcurrent})
 * @param maxRetries     retries after 429/529 before giving up
 * @param backoff        first retry delay, doubled on each retry
 * @param minScore       a passage is kept only if Jev's expected level reaches this (2 = "contains an applicable rule")
 * @param maxChangeChars how much of the change each call sends (the same change goes with every candidate)
 * @param breakerThreshold rankings in a row that fell back before the circuit breaker stops calling Jev
 * @param breakerOpenFor how long the breaker skips Jev before one review tries again
 */
@ConfigurationProperties("reviewer.jev")
public record JevProperties(
		@DefaultValue("https://api.typesafe.ai") String baseUrl,
		@DefaultValue("") String apiKey,
		@DefaultValue("jev-latest") String model,
		@DefaultValue("5s") Duration timeout,
		@DefaultValue("4") int concurrency,
		@DefaultValue("2") int maxRetries,
		@DefaultValue("500ms") Duration backoff,
		@DefaultValue("2.0") double minScore,
		@DefaultValue("4000") int maxChangeChars,
		@DefaultValue("3") int breakerThreshold,
		@DefaultValue("2m") Duration breakerOpenFor) {

	@ConstructorBinding
	public JevProperties {
		if (concurrency < 1 || maxRetries < 0 || maxChangeChars < 1) {
			throw new IllegalArgumentException("need concurrency >= 1, maxRetries >= 0 and maxChangeChars >= 1");
		}
		if (minScore < 0 || minScore > 3) {
			throw new IllegalArgumentException("minScore must be within the rubric's levels 0-3");
		}
		if (breakerThreshold < 1 || breakerOpenFor == null || breakerOpenFor.isNegative()) {
			throw new IllegalArgumentException("need breakerThreshold >= 1 and a non-negative breakerOpenFor");
		}
		apiKey = apiKey == null ? "" : apiKey.strip();
	}

	/** Without the breaker settings: their defaults (3 rankings, 2 minutes). */
	public JevProperties(String baseUrl, String apiKey, String model, Duration timeout, int concurrency, int maxRetries,
			Duration backoff, double minScore, int maxChangeChars) {
		this(baseUrl, apiKey, model, timeout, concurrency, maxRetries, backoff, minScore, maxChangeChars, 3, Duration.ofMinutes(2));
	}

	public boolean configured() {
		return !apiKey.isEmpty();
	}

	/** Never print the key (a record's default toString would). */
	@Override
	public String toString() {
		return "JevProperties[baseUrl=%s, apiKey=%s, model=%s, timeout=%s, concurrency=%d, maxRetries=%d, backoff=%s, minScore=%s, maxChangeChars=%d, breakerThreshold=%d, breakerOpenFor=%s]"
				.formatted(baseUrl, configured() ? "***" : "<none>", model, timeout, concurrency, maxRetries, backoff, minScore, maxChangeChars,
						breakerThreshold, breakerOpenFor);
	}
}
