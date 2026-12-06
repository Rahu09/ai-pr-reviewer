package io.github.rahu09.prreviewer.knowledge.jev;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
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
		@DefaultValue("4000") int maxChangeChars) {

	public JevProperties {
		if (concurrency < 1 || maxRetries < 0 || maxChangeChars < 1) {
			throw new IllegalArgumentException("need concurrency >= 1, maxRetries >= 0 and maxChangeChars >= 1");
		}
		if (minScore < 0 || minScore > 3) {
			throw new IllegalArgumentException("minScore must be within the rubric's levels 0-3");
		}
		apiKey = apiKey == null ? "" : apiKey.strip();
	}

	public boolean configured() {
		return !apiKey.isEmpty();
	}

	/** Never print the key (a record's default toString would). */
	@Override
	public String toString() {
		return "JevProperties[baseUrl=%s, apiKey=%s, model=%s, timeout=%s, concurrency=%d, maxRetries=%d, backoff=%s, minScore=%s, maxChangeChars=%d]"
				.formatted(baseUrl, configured() ? "***" : "<none>", model, timeout, concurrency, maxRetries, backoff, minScore, maxChangeChars);
	}
}
