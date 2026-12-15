package io.github.rahu09.prreviewer.queue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.rahu09.prreviewer.StubReviewGeneratorConfiguration;
import io.github.rahu09.prreviewer.TestcontainersConfiguration;
import io.github.rahu09.prreviewer.queue.ReviewRequestRepository.EnqueueResult;
import io.github.rahu09.prreviewer.queue.ReviewRequestRepository.NewRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The queue against real Postgres: idempotent intake, and claims that are exclusive under real concurrency. Every thread
 * claims through the repository, so each has its own connection and transaction (pitfalls §9).
 */
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, StubReviewGeneratorConfiguration.class })
@SpringBootTest
class ReviewRequestQueueTest {

	private static final String REPO = "Rahu09/order-service-demo";
	private static final String VERSION = "0123456789ab";
	private static final int NO_CAP = 1000;

	@Autowired
	ReviewRequestRepository queue;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	PlatformTransactionManager transactions;

	@BeforeEach
	void emptyQueue() {
		// claimNext takes the oldest due request of ANY repo, so leftovers from other test classes must not be in the way.
		jdbc.sql("DELETE FROM review_requests").update();
	}

	private static NewRequest request(int pr, String sha) {
		return new NewRequest(REPO, pr, sha, VERSION);
	}

	private ReviewRequest stored(int pr, String sha) {
		return jdbc.sql("SELECT * FROM review_requests WHERE repo = :repo AND pr_number = :pr AND head_sha = :sha AND config_version = :v")
				.param("repo", REPO).param("pr", pr).param("sha", sha).param("v", VERSION)
				.query(JdbcReviewRequestRepository::map).single();
	}

	private void setState(int pr, String sha, RequestStatus status, int attempts, String lastError) {
		jdbc.sql("UPDATE review_requests SET status = :status, attempts = :attempts, last_error = :error WHERE pr_number = :pr AND head_sha = :sha")
				.param("status", status.name()).param("attempts", attempts).param("error", lastError).param("pr", pr).param("sha", sha)
				.update();
	}

	// --- intake -----------------------------------------------------------------------------------------------------

	@Test
	void theSameCommitIsQueuedOnce() {
		assertThat(queue.enqueue(request(1, "a"))).isEqualTo(EnqueueResult.CREATED);
		assertThat(queue.enqueue(request(1, "a"))).isEqualTo(EnqueueResult.UNCHANGED);

		ReviewRequest r = stored(1, "a");
		assertThat(r.status()).isEqualTo(RequestStatus.QUEUED);
		assertThat(r.attempts()).isZero();
		assertThat(r.claimId()).isNull();
		assertThat(jdbc.sql("SELECT count(*) FROM review_requests").query(Long.class).single()).isEqualTo(1);
	}

	@Test
	void aFailedSkippedOrSupersededCommitIsRequeuedWithAFreshStart() {
		for (RequestStatus status : List.of(RequestStatus.FAILED, RequestStatus.SKIPPED, RequestStatus.SUPERSEDED)) {
			String sha = "sha-" + status;
			queue.enqueue(request(2, sha));
			setState(2, sha, status, 3, "boom");

			assertThat(queue.enqueue(request(2, sha))).as(status.name()).isEqualTo(EnqueueResult.REQUEUED);

			ReviewRequest r = stored(2, sha);
			assertThat(r.status()).as(status.name()).isEqualTo(RequestStatus.QUEUED);
			assertThat(r.attempts()).as(status.name()).isZero();
			assertThat(r.lastError()).as(status.name()).isNull();
		}
	}

	@Test
	void aSucceededOrRunningCommitIsLeftAlone() {
		for (RequestStatus status : List.of(RequestStatus.SUCCEEDED, RequestStatus.RUNNING)) {
			String sha = "sha-" + status;
			queue.enqueue(request(3, sha));
			setState(3, sha, status, 1, null);

			assertThat(queue.enqueue(request(3, sha))).as(status.name()).isEqualTo(EnqueueResult.UNCHANGED);
			assertThat(stored(3, sha).status()).as(status.name()).isEqualTo(status);
			assertThat(stored(3, sha).attempts()).as(status.name()).isEqualTo(1);
		}
	}

	@Test
	void aNewCommitSupersedesOnlyTheQueuedRequestsOfOlderCommitsOfThatPr() {
		queue.enqueue(request(4, "old-queued"));
		queue.enqueue(request(4, "old-running"));
		setState(4, "old-running", RequestStatus.RUNNING, 1, null);
		queue.enqueue(request(5, "other-pr"));

		assertThat(queue.supersedeOlder(REPO, 4, "new")).isEqualTo(1);

		assertThat(stored(4, "old-queued").status()).isEqualTo(RequestStatus.SUPERSEDED);
		assertThat(stored(4, "old-running").status()).isEqualTo(RequestStatus.RUNNING);   // the worker's business (Chunk 13)
		assertThat(stored(5, "other-pr").status()).isEqualTo(RequestStatus.QUEUED);
	}

	// --- claiming ---------------------------------------------------------------------------------------------------

	@Test
	void aClaimMarksTheOldestDueRequestRunningWithANewFencingTokenAndOneMoreAttempt() {
		queue.enqueue(request(10, "first"));
		queue.enqueue(request(11, "second"));

		ReviewRequest claimed = queue.claimNext(NO_CAP).orElseThrow();

		assertThat(claimed.headSha()).isEqualTo("first");
		assertThat(claimed.status()).isEqualTo(RequestStatus.RUNNING);
		assertThat(claimed.attempts()).isEqualTo(1);
		assertThat(claimed.claimId()).isNotNull();
		assertThat(claimed.lockedAt()).isNotNull();
		assertThat(claimed.firstClaimedAt()).isNotNull();

		// Put back (as retries will do in Chunk 13): the next claim is a new attempt with a NEW token, the first claim time stays.
		setState(10, "first", RequestStatus.QUEUED, 1, null);
		ReviewRequest again = queue.claimNext(NO_CAP).orElseThrow();
		assertThat(again.id()).isEqualTo(claimed.id());
		assertThat(again.attempts()).isEqualTo(2);
		assertThat(again.claimId()).isNotEqualTo(claimed.claimId());
		assertThat(again.firstClaimedAt()).isEqualTo(claimed.firstClaimedAt());
	}

	@Test
	void aRequestThatIsNotDueYetIsNeverClaimed() {
		queue.enqueue(request(12, "later"));
		jdbc.sql("UPDATE review_requests SET next_attempt_at = now() + interval '1 hour'").update();

		assertThat(queue.claimNext(NO_CAP)).isEmpty();
		assertThat(stored(12, "later").status()).isEqualTo(RequestStatus.QUEUED);
	}

	@Test
	void concurrentClaimersNeverReceiveTheSameRequest() throws Exception {
		int requests = 40;
		for (int pr = 100; pr < 100 + requests; pr++) {
			queue.enqueue(request(pr, "sha"));
		}
		List<UUID> claimed = Collections.synchronizedList(new ArrayList<>());
		var start = new CyclicBarrier(8);

		try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
			List<Future<?>> workers = new ArrayList<>();
			for (int t = 0; t < 8; t++) {
				workers.add(pool.submit(() -> {
					start.await();
					for (Optional<ReviewRequest> next = queue.claimNext(NO_CAP); next.isPresent(); next = queue.claimNext(NO_CAP)) {
						claimed.add(next.get().id());
					}
					return null;
				}));
			}
			for (Future<?> w : workers) {
				w.get(30, TimeUnit.SECONDS);
			}
		}

		assertThat(claimed).hasSize(requests).doesNotHaveDuplicates();
		assertThat(jdbc.sql("SELECT count(*) FROM review_requests WHERE status = 'RUNNING'").query(Long.class).single()).isEqualTo(requests);
	}

	@Test
	void twoQueuedRequestsOfOnePrNeverRunAtOnceEvenWhenClaimedAtTheSameMoment() throws Exception {
		// Both QUEUED together: lease recovery can put an old commit back while the new commit's request waits (Chunk 13).
		queue.enqueue(request(20, "old"));
		queue.enqueue(request(20, "new"));
		var start = new CyclicBarrier(2);

		List<Optional<ReviewRequest>> results;
		try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
			Future<Optional<ReviewRequest>> a = pool.submit(() -> {
				start.await();
				return queue.claimNext(NO_CAP);
			});
			Future<Optional<ReviewRequest>> b = pool.submit(() -> {
				start.await();
				return queue.claimNext(NO_CAP);
			});
			results = List.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS));
		}

		assertThat(results.stream().filter(Optional::isPresent).count()).isEqualTo(1);
		assertThat(queue.claimNext(NO_CAP)).as("the PR still has a RUNNING request").isEmpty();
		assertThat(jdbc.sql("SELECT count(*) FROM review_requests WHERE status = 'RUNNING'").query(Long.class).single()).isEqualTo(1);
	}

	@Test
	void theDatabaseItselfRefusesASecondRunningRequestForOnePr() {
		queue.enqueue(request(30, "a"));
		queue.enqueue(request(30, "b"));
		setState(30, "a", RequestStatus.RUNNING, 1, null);

		// Not through the claim query: straight at the partial unique index.
		assertThatThrownBy(() -> setState(30, "b", RequestStatus.RUNNING, 1, null)).isInstanceOf(DuplicateKeyException.class);

		queue.enqueue(request(31, "a"));
		setState(31, "a", RequestStatus.RUNNING, 1, null);   // another PR may run at the same time
	}

	/*
	 * The case the index exists for. Transaction A has made PR 40's "a" RUNNING but not committed. Under READ COMMITTED a
	 * claim does not see that row, so NOT EXISTS passes and it picks PR 40's "b"; its UPDATE then waits on the index entry
	 * A holds. When A commits, the claim gets a unique violation, which must mean "nothing claimed", not an error.
	 */
	@Test
	void aClaimThatLosesTheRaceToTheIndexReturnsNothing() throws Exception {
		queue.enqueue(request(40, "a"));
		queue.enqueue(request(40, "b"));
		var holding = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var tx = new TransactionTemplate(transactions);

		try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
			Future<?> other = pool.submit(() -> tx.executeWithoutResult(_ -> {
				setState(40, "a", RequestStatus.RUNNING, 1, null);
				holding.countDown();
				await(release);
			}));
			assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();

			Future<Optional<ReviewRequest>> claim = pool.submit(() -> queue.claimNext(NO_CAP));
			waitUntilALockIsAwaited(Duration.ofSeconds(10));
			release.countDown();

			other.get(30, TimeUnit.SECONDS);
			assertThat(claim.get(30, TimeUnit.SECONDS)).isEmpty();
		}
		assertThat(stored(40, "a").status()).isEqualTo(RequestStatus.RUNNING);
		assertThat(stored(40, "b").status()).isEqualTo(RequestStatus.QUEUED);
	}

	// --- the daily cap (Chunk 13) -------------------------------------------------------------------------------------

	@Test
	void theDailyCapIsExactUnderConcurrencyAndTheRestIsSkippedWithTheReason() throws Exception {
		for (int pr = 50; pr < 55; pr++) {
			queue.enqueue(request(pr, "sha"));
		}
		var start = new CyclicBarrier(5);
		try (ExecutorService pool = Executors.newFixedThreadPool(5)) {
			List<Future<Optional<ReviewRequest>>> claims = new ArrayList<>();
			for (int t = 0; t < 5; t++) {
				claims.add(pool.submit(() -> {
					start.await();
					return queue.claimNext(2);
				}));
			}
			for (var claim : claims) {
				claim.get(30, TimeUnit.SECONDS);
			}
		}

		assertThat(count(RequestStatus.RUNNING)).isEqualTo(2);
		assertThat(count(RequestStatus.SKIPPED)).isEqualTo(3);
		assertThat(jdbc.sql("SELECT DISTINCT last_error FROM review_requests WHERE status = 'SKIPPED'").query(String.class).single())
				.isEqualTo("daily cap of 2 reviews reached");
	}

	@Test
	void aRetryKeepsItsSlotAndYesterdaysReviewsDoNotCount() {
		queue.enqueue(request(60, "sha"));
		ReviewRequest first = queue.claimNext(1).orElseThrow();
		assertThat(queue.retryLater(first, Duration.ZERO, "503")).isTrue();

		assertThat(queue.claimNext(1)).as("the retry, although the cap of 1 is used up").isPresent();

		queue.enqueue(request(61, "sha"));
		jdbc.sql("UPDATE review_requests SET first_claimed_at = first_claimed_at - interval '1 day' WHERE pr_number = 60").update();
		assertThat(queue.claimNext(1)).as("a new day has free slots").hasValueSatisfying(r -> assertThat(r.prNumber()).isEqualTo(61));
	}

	// --- fencing, retry, recovery, release (Chunk 13) -------------------------------------------------------------------

	@Test
	void aZombieWorkersWritesChangeNothingOnceItsLeaseWasTakenOver() {
		queue.enqueue(request(70, "sha"));
		ReviewRequest zombie = queue.claimNext(NO_CAP).orElseThrow();
		expireLease(70);
		assertThat(queue.recoverExpired(LEASE, 3)).isEqualTo(1);
		ReviewRequest current = queue.claimNext(NO_CAP).orElseThrow();
		assertThat(current.id()).isEqualTo(zombie.id());

		assertThat(queue.stillHeld(zombie)).isFalse();
		assertThat(queue.finish(zombie, RequestStatus.FAILED, "late")).isFalse();
		assertThat(queue.retryLater(zombie, Duration.ZERO, "late")).isFalse();
		assertThat(queue.release(zombie)).isFalse();
		assertThat(queue.attachRun(zombie, UUID.randomUUID())).isFalse();

		assertThat(stored(70, "sha").status()).isEqualTo(RequestStatus.RUNNING);
		assertThat(queue.stillHeld(current)).isTrue();
		assertThat(queue.finish(current, RequestStatus.SUCCEEDED, null)).isTrue();
		assertThat(stored(70, "sha").status()).isEqualTo(RequestStatus.SUCCEEDED);
	}

	@Test
	void anExpiredLeaseIsRequeuedUntilTheAttemptsAreUsedUpAndALiveOneIsLeftAlone() {
		queue.enqueue(request(71, "sha"));
		queue.claimNext(NO_CAP);
		assertThat(queue.recoverExpired(LEASE, 2)).as("still within its lease").isZero();

		expireLease(71);
		queue.recoverExpired(LEASE, 2);
		assertThat(stored(71, "sha").status()).isEqualTo(RequestStatus.QUEUED);
		assertThat(stored(71, "sha").attempts()).as("a crash costs the attempt").isEqualTo(1);

		queue.claimNext(NO_CAP);
		expireLease(71);
		queue.recoverExpired(LEASE, 2);
		assertThat(stored(71, "sha").status()).isEqualTo(RequestStatus.FAILED);
		assertThat(stored(71, "sha").lastError()).contains("lease expired during attempt 2");
	}

	@Test
	void unfinishedWorkIsSupersededInsteadOfRequeuedWhenANewerCommitWaits() {
		for (int pr : List.of(80, 81, 82)) {
			queue.enqueue(request(pr, "old"));
		}
		ReviewRequest crashed = queue.claimNext(NO_CAP).orElseThrow();
		ReviewRequest failed = queue.claimNext(NO_CAP).orElseThrow();
		ReviewRequest stopped = queue.claimNext(NO_CAP).orElseThrow();
		for (int pr : List.of(80, 81, 82)) {
			queue.enqueue(request(pr, "new"));
		}

		expireLease(crashed.prNumber());
		queue.recoverExpired(LEASE, 3);
		queue.retryLater(failed, Duration.ZERO, "503");
		queue.release(stopped);

		for (int pr : List.of(80, 81, 82)) {
			assertThat(stored(pr, "old").status()).as("PR " + pr).isEqualTo(RequestStatus.SUPERSEDED);
			assertThat(stored(pr, "new").status()).as("PR " + pr).isEqualTo(RequestStatus.QUEUED);
		}
	}

	private static final Duration LEASE = Duration.ofMinutes(15);

	private void expireLease(int pr) {
		jdbc.sql("UPDATE review_requests SET locked_at = now() - interval '16 minutes' WHERE pr_number = :pr AND status = 'RUNNING'").param("pr", pr).update();
	}

	private long count(RequestStatus status) {
		return jdbc.sql("SELECT count(*) FROM review_requests WHERE status = :s").param("s", status.name()).query(Long.class).single();
	}

	private void waitUntilALockIsAwaited(Duration timeout) throws InterruptedException {
		long deadline = System.nanoTime() + timeout.toNanos();
		while (jdbc.sql("SELECT count(*) FROM pg_locks WHERE NOT granted").query(Long.class).single() == 0) {
			assertThat(System.nanoTime()).as("the claim should be waiting on the index").isLessThan(deadline);
			Thread.sleep(20);
		}
	}

	private static void await(CountDownLatch latch) {
		try {
			assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(e);
		}
	}
}
