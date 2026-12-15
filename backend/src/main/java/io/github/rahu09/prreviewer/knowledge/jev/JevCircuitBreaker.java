package io.github.rahu09.prreviewer.knowledge.jev;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Stops calling Jev while it is down (ADR-0007 addendum, 2026-12-07). Without it, every review during an outage waits
 * for up to 8 calls × timeout × retries before falling back to similarity anyway.
 *
 * <p>The unit is a <em>ranking</em> (one review), not a single call: a ranking either used Jev or fell back.
 * <ul>
 * <li><b>CLOSED:</b> rank normally. After {@code threshold} fallbacks in a row, open.</li>
 * <li><b>OPEN:</b> skip Jev (fall back at once) until {@code openFor} has passed.</li>
 * <li><b>HALF_OPEN:</b> let exactly one ranking try; its success closes the breaker, its failure opens it again.
 * Others arriving meanwhile still skip Jev.</li>
 * </ul>
 * In memory and per instance: a restart closes it, which is fine for a fallback that only saves time.
 */
@Component
public class JevCircuitBreaker {

	private static final Logger log = LoggerFactory.getLogger(JevCircuitBreaker.class);

	enum State { CLOSED, OPEN, HALF_OPEN }

	private final int threshold;
	private final Duration openFor;
	private final Clock clock;

	private State state = State.CLOSED;
	private int failuresInARow;
	private Instant openUntil = Instant.MIN;
	private Instant trialStarted = Instant.MIN;

	@Autowired
	public JevCircuitBreaker(JevProperties properties) {
		this(properties.breakerThreshold(), properties.breakerOpenFor(), Clock.systemUTC());
	}

	JevCircuitBreaker(int threshold, Duration openFor, Clock clock) {
		this.threshold = threshold;
		this.openFor = openFor;
		this.clock = clock;
	}

	/**
	 * Empty if this ranking may call Jev; otherwise why not, for the run's fallback reason. Moving from OPEN to
	 * HALF_OPEN hands the single trial to the caller that gets an empty answer.
	 */
	public synchronized Optional<String> skipReason() {
		return switch (state) {
			case CLOSED -> Optional.empty();
			case HALF_OPEN -> {
				// A trial that never reported back (its thread died) must not block Jev for good: retry after openFor.
				if (clock.instant().isBefore(trialStarted.plus(openFor))) {
					yield Optional.of("Jev circuit half-open: another review is testing whether Jev is back");
				}
				trialStarted = clock.instant();
				yield Optional.empty();
			}
			case OPEN -> {
				if (clock.instant().isBefore(openUntil)) {
					yield Optional.of("Jev circuit open until %s after %d failed rankings in a row".formatted(openUntil, failuresInARow));
				}
				state = State.HALF_OPEN;
				trialStarted = clock.instant();
				log.info("Jev circuit half-open: one review tries Jev again");
				yield Optional.empty();
			}
		};
	}

	/** The ranking used Jev's answers. */
	public synchronized void recordSuccess() {
		if (state != State.CLOSED) {
			log.info("Jev circuit closed: Jev answered again");
		}
		state = State.CLOSED;
		failuresInARow = 0;
	}

	/** The ranking fell back because Jev calls failed. */
	public synchronized void recordFailure() {
		failuresInARow++;
		if (state == State.HALF_OPEN || failuresInARow >= threshold) {
			openUntil = clock.instant().plus(openFor);
			if (state != State.OPEN) {
				log.warn("Jev circuit open for {} after {} failed rankings in a row: reviews use similarity ranking meanwhile",
						openFor, failuresInARow);
			}
			state = State.OPEN;
		}
	}

	synchronized State state() {
		return state;
	}

	/** Back to CLOSED with no history: for tests that share one application context. */
	public synchronized void reset() {
		state = State.CLOSED;
		failuresInARow = 0;
		openUntil = Instant.MIN;
		trialStarted = Instant.MIN;
	}
}
