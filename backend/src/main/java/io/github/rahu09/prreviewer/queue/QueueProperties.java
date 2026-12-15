package io.github.rahu09.prreviewer.queue;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Worker settings ({@code worker-enabled} is read by {@link QueueConfiguration}).
 *
 * @param lease   how long a claim may stay RUNNING before it counts as dead; must exceed the slowest possible review
 *                (the arithmetic is in application.yml)
 * @param backoff wait after the first failed attempt; each further wait is four times longer
 */
@ConfigurationProperties("reviewer.queue")
public record QueueProperties(
		@DefaultValue("3") int maxConcurrent,
		@DefaultValue("3") int maxAttempts,
		@DefaultValue("30s") Duration backoff,
		@DefaultValue("15m") Duration lease,
		@DefaultValue("30s") Duration shutdownGrace) {

	public QueueProperties {
		if (maxConcurrent < 1 || maxAttempts < 1 || !lease.isPositive() || backoff.isNegative() || shutdownGrace.isNegative()) {
			throw new IllegalArgumentException("reviewer.queue values must be positive");
		}
	}

	/** 30 s, 2 min, 8 min... after attempt 1, 2, 3... */
	public Duration backoffAfter(int attempts) {
		return backoff.multipliedBy(1L << (2 * (Math.clamp(attempts, 1, 10) - 1)));
	}
}
