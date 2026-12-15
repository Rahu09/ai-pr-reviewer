package io.github.rahu09.prreviewer.knowledge.jev;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** The breaker's states with a clock the test moves by hand. */
class JevCircuitBreakerTest {

	/** A clock that only moves when the test says so. */
	static final class ManualClock extends Clock {
		private Instant now = Instant.parse("2026-12-07T10:00:00Z");

		void advance(Duration d) {
			now = now.plus(d);
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}
	}

	private final ManualClock clock = new ManualClock();
	private final JevCircuitBreaker breaker = new JevCircuitBreaker(3, Duration.ofMinutes(2), clock);

	private void fail(int times) {
		for (int i = 0; i < times; i++) {
			assertThat(breaker.skipReason()).isEmpty();
			breaker.recordFailure();
		}
	}

	@Test
	void opensOnlyAfterTheThresholdOfFailuresInARow() {
		fail(2);
		breaker.recordSuccess(); // a success in between resets the count
		fail(2);
		assertThat(breaker.state()).isEqualTo(JevCircuitBreaker.State.CLOSED);

		fail(1);

		assertThat(breaker.state()).isEqualTo(JevCircuitBreaker.State.OPEN);
		assertThat(breaker.skipReason()).hasValueSatisfying(r -> assertThat(r).contains("open until").contains("3 failed rankings"));
	}

	@Test
	void afterTheWaitExactlyOneReviewTriesAgain() {
		fail(3);
		clock.advance(Duration.ofMinutes(2));

		assertThat(breaker.skipReason()).as("the trial").isEmpty();
		assertThat(breaker.skipReason()).as("everyone else while the trial runs").hasValueSatisfying(r -> assertThat(r).contains("half-open"));
	}

	@Test
	void aSuccessfulTrialClosesTheCircuit() {
		fail(3);
		clock.advance(Duration.ofMinutes(2));
		assertThat(breaker.skipReason()).isEmpty();

		breaker.recordSuccess();

		assertThat(breaker.state()).isEqualTo(JevCircuitBreaker.State.CLOSED);
		assertThat(breaker.skipReason()).isEmpty();
	}

	@Test
	void aFailedTrialOpensItAgainForAnotherFullWait() {
		fail(3);
		clock.advance(Duration.ofMinutes(2));
		assertThat(breaker.skipReason()).isEmpty();

		breaker.recordFailure();
		clock.advance(Duration.ofMinutes(1));

		assertThat(breaker.state()).isEqualTo(JevCircuitBreaker.State.OPEN);
		assertThat(breaker.skipReason()).isPresent();
	}

	@Test
	void aTrialThatNeverReportsBackDoesNotBlockJevForGood() {
		fail(3);
		clock.advance(Duration.ofMinutes(2));
		assertThat(breaker.skipReason()).as("the trial, which then never reports").isEmpty();

		clock.advance(Duration.ofMinutes(2));

		assertThat(breaker.skipReason()).as("a new trial").isEmpty();
	}
}
