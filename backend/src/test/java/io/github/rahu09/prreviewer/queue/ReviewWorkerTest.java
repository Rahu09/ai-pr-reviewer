package io.github.rahu09.prreviewer.queue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import io.github.rahu09.prreviewer.TestcontainersConfiguration;
import io.github.rahu09.prreviewer.github.FakeGitHub;
import io.github.rahu09.prreviewer.github.GitHubSnapshotProvider;
import io.github.rahu09.prreviewer.knowledge.model.EvidenceSet;
import io.github.rahu09.prreviewer.publishing.ReviewPublisher;
import io.github.rahu09.prreviewer.queue.ReviewRequestRepository.NewRequest;
import io.github.rahu09.prreviewer.review.ReviewGenerationException;
import io.github.rahu09.prreviewer.review.ReviewGenerationException.Kind;
import io.github.rahu09.prreviewer.review.ReviewGenerator;
import io.github.rahu09.prreviewer.review.ReviewLimits;
import io.github.rahu09.prreviewer.review.ReviewOrchestrator;
import io.github.rahu09.prreviewer.review.ReviewSettings;
import io.github.rahu09.prreviewer.review.model.CandidateFindings;
import io.github.rahu09.prreviewer.review.model.GenerationResult;
import io.github.rahu09.prreviewer.review.run.ReviewRunRepository;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * The worker's failure behaviour, with real Postgres and a GitHub that remembers what was posted. Each test asks two
 * questions: how many reviews are on the PR, and how often was the model called?
 */
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, ReviewWorkerTest.Fakes.class })
@SpringBootTest(properties = { "reviewer.github.pat=fake-token", "reviewer.github-app.id=" })
class ReviewWorkerTest {

	private static final String REPO = "Rahu09/order-service-demo";
	private static final int PR = 1;

	/** What the model does on each call; set per test. */
	static class ScriptedGenerator implements ReviewGenerator {

		final AtomicInteger calls = new AtomicInteger();
		volatile Runnable onCall = () -> { };

		@Override
		public GenerationResult generate(String annotatedDiff, EvidenceSet evidence) {
			calls.incrementAndGet();
			onCall.run();
			return new GenerationResult(new CandidateFindings(null), "stub", "stub-model", "review-v2", 0, 0);
		}
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class Fakes {

		@Bean
		ScriptedGenerator scriptedGenerator() {
			return new ScriptedGenerator();
		}

		@Bean
		FakeGitHub fakeGitHub() {
			return new FakeGitHub();
		}

		@Bean
		DynamicPropertyRegistrar githubUrl(FakeGitHub github) {
			return registry -> registry.add("reviewer.github.api-url", github::url);
		}
	}

	@Autowired
	ReviewRequestRepository queue;

	@Autowired
	ReviewRunRepository runs;

	@Autowired
	ReviewOrchestrator orchestrator;

	@Autowired
	GitHubSnapshotProvider snapshots;

	@Autowired
	ReviewPublisher publisher;

	@Autowired
	ReviewLimits limits;

	@Autowired
	ReviewSettings settings;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	ScriptedGenerator generator;

	@Autowired
	FakeGitHub github;

	private ReviewWorker worker;

	@BeforeEach
	void start() {
		jdbc.sql("DELETE FROM review_requests").update();
		github.reset();
		generator.calls.set(0);
		generator.onCall = () -> { };
		worker = startWorker(queue, Duration.ofSeconds(30));
	}

	@AfterEach
	void stop() {
		worker.stop();
	}

	private ReviewWorker startWorker(ReviewRequestRepository requests, Duration grace) {
		var properties = new QueueProperties(3, 3, Duration.ofSeconds(30), Duration.ofMinutes(15), grace);
		var started = new ReviewWorker(requests, runs, orchestrator, snapshots, publisher, properties, limits);
		started.start();
		return started;
	}

	private UUID push(String sha) {
		github.push(PR, sha);
		queue.supersedeOlder(REPO, PR, sha);
		queue.enqueue(new NewRequest(REPO, PR, sha, settings.configVersion()));
		return jdbc.sql("SELECT id FROM review_requests WHERE head_sha = :sha").param("sha", sha).query(UUID.class).single();
	}

	private ReviewRequest request(UUID id) {
		return queue.find(id).orElseThrow();
	}

	private ReviewRequest pollUntilSettled(UUID id) {
		worker.poll();
		await().atMost(Duration.ofSeconds(20)).until(() -> request(id).status() != RequestStatus.RUNNING);
		return request(id);
	}

	private void makeDue(UUID id) {
		jdbc.sql("UPDATE review_requests SET next_attempt_at = now() WHERE id = :id").param("id", id).update();
	}

	private void expireLease(UUID id) {
		jdbc.sql("UPDATE review_requests SET locked_at = now() - interval '16 minutes' WHERE id = :id").param("id", id).update();
	}

	private double secondsUntilNextAttempt(UUID id) {
		return jdbc.sql("SELECT extract(epoch FROM next_attempt_at - updated_at)::float8 FROM review_requests WHERE id = :id")
				.param("id", id).query(Double.class).single();
	}

	private static Runnable failing(Kind kind, int status) {
		return () -> {
			throw new ReviewGenerationException("LLM call failed: " + kind + " " + status, kind, status, null);
		};
	}

	@Test
	void aQueuedRequestIsReviewedAndPostedAndPointsAtItsRun() {
		UUID id = push("sha1");

		ReviewRequest done = pollUntilSettled(id);

		assertThat(done.status()).isEqualTo(RequestStatus.SUCCEEDED);
		assertThat(done.claimId()).isNull();
		assertThat(github.reviewsOn(PR)).hasSize(1);
		assertThat(jdbc.sql("SELECT request_id FROM review_runs WHERE id = :run").param("run", done.latestRunId()).query(UUID.class).single())
				.isEqualTo(id);
	}

	@Test
	void aWorkerThatDiesAfterPublishingIsRecoveredAndTheReviewIsPostedExactlyOnce() {
		UUID id = push("sha1");
		// This worker can never write a final status, as if its process died right after GitHub accepted the review.
		ReviewRequestRepository dying = mock(ReviewRequestRepository.class, delegatesTo(queue));
		var dead = new DataAccessResourceFailureException("the process is gone");
		doThrow(dead).when(dying).finish(any(), any(), any());
		doThrow(dead).when(dying).retryLater(any(), any(), any());
		ReviewWorker doomed = startWorker(dying, Duration.ofSeconds(30));
		doomed.poll();
		doomed.stop();
		assertThat(github.reviewsOn(PR)).hasSize(1);
		assertThat(request(id).status()).isEqualTo(RequestStatus.RUNNING);
		// The worst moment: it died even before it could store GitHub's review id, so only the marker on the PR knows.
		jdbc.sql("UPDATE review_runs SET github_review_id = NULL, published_at = NULL WHERE request_id = :id").param("id", id).update();

		worker.poll();
		assertThat(request(id).attempts()).as("still within the lease: left alone").isEqualTo(1);

		expireLease(id);
		ReviewRequest recovered = pollUntilSettled(id);

		assertThat(recovered.status()).isEqualTo(RequestStatus.SUCCEEDED);
		assertThat(recovered.attempts()).isEqualTo(2);
		assertThat(github.reviewsOn(PR)).as("exactly once").hasSize(1);
		assertThat(generator.calls).as("the finished run was reused").hasValue(1);
	}

	@Test
	void aSlowWorkerWhoseLeaseWasTakenOverPostsNothing() throws Exception {
		UUID id = push("sha1");
		var slowIsInTheModel = new CountDownLatch(1);
		var slowMayGoOn = new CountDownLatch(1);
		generator.onCall = () -> {
			slowIsInTheModel.countDown();
			awaitLatch(slowMayGoOn);
		};
		worker.poll();
		assertThat(slowIsInTheModel.await(20, TimeUnit.SECONDS)).isTrue();

		// Its lease runs out and another attempt takes the request.
		expireLease(id);
		queue.recoverExpired(Duration.ofMinutes(15), 3);
		ReviewRequest current = queue.claimNext(1000).orElseThrow();
		slowMayGoOn.countDown();
		worker.stop(); // waits for the slow review to end

		assertThat(github.reviewsOn(PR)).isEmpty();
		assertThat(request(id).status()).isEqualTo(RequestStatus.RUNNING);
		assertThat(request(id).claimId()).as("the new attempt still owns it").isEqualTo(current.claimId());
	}

	@Test
	void aBusyModelIsRetriedWithGrowingDelaysAndFailsAfterTheLastAttempt() {
		generator.onCall = failing(Kind.HTTP_STATUS, 503);
		UUID id = push("sha1");

		ReviewRequest first = pollUntilSettled(id);
		assertThat(first.status()).isEqualTo(RequestStatus.QUEUED);
		assertThat(first.lastError()).contains("503");
		assertThat(secondsUntilNextAttempt(id)).isEqualTo(30);
		worker.poll();
		assertThat(generator.calls).as("not due yet").hasValue(1);

		makeDue(id);
		generator.onCall = failing(Kind.HTTP_STATUS, 429);
		assertThat(pollUntilSettled(id).status()).isEqualTo(RequestStatus.QUEUED);
		assertThat(secondsUntilNextAttempt(id)).isEqualTo(120);

		makeDue(id);
		ReviewRequest last = pollUntilSettled(id);
		assertThat(last.status()).isEqualTo(RequestStatus.FAILED);
		assertThat(last.lastError()).contains("gave up after 3 attempts").contains("429");
		assertThat(generator.calls).hasValue(3);
	}

	@Test
	void aRefusedKeyFailsAtOnceAndAManualRetryStartsOver() {
		generator.onCall = failing(Kind.HTTP_STATUS, 403);
		UUID id = push("sha1");

		ReviewRequest failed = pollUntilSettled(id);
		assertThat(failed.status()).isEqualTo(RequestStatus.FAILED);
		assertThat(failed.attempts()).isEqualTo(1);
		assertThat(failed.lastError()).contains("403");

		generator.onCall = () -> { }; // the key was fixed
		assertThat(queue.requeueFailed(id)).isTrue();
		assertThat(pollUntilSettled(id).status()).isEqualTo(RequestStatus.SUCCEEDED);
		assertThat(github.reviewsOn(PR)).hasSize(1);
	}

	@Test
	void anUnexpectedErrorIsRecordedInsteadOfDisappearingWithItsThread() {
		generator.onCall = () -> {
			throw new StackOverflowError("a bug");
		};

		ReviewRequest failed = pollUntilSettled(push("sha1"));

		assertThat(failed.status()).isEqualTo(RequestStatus.FAILED);
		assertThat(failed.lastError()).contains("StackOverflowError");
	}

	@Test
	void aGitHub502OnPublishIsRetriedWithoutASecondModelCall() {
		github.failNextPostWith(502);
		UUID id = push("sha1");

		assertThat(pollUntilSettled(id).status()).isEqualTo(RequestStatus.QUEUED);
		assertThat(github.reviewsOn(PR)).isEmpty();

		makeDue(id);
		assertThat(pollUntilSettled(id).status()).isEqualTo(RequestStatus.SUCCEEDED);
		assertThat(github.reviewsOn(PR)).hasSize(1);
		assertThat(generator.calls).hasValue(1);
	}

	@Test
	void aLostResponseFromGitHubDoesNotLeadToASecondReview() {
		github.loseNextPostResponse();
		UUID id = push("sha1");
		assertThat(pollUntilSettled(id).status()).isEqualTo(RequestStatus.QUEUED);

		makeDue(id);

		assertThat(pollUntilSettled(id).status()).isEqualTo(RequestStatus.SUCCEEDED);
		assertThat(github.reviewsOn(PR)).hasSize(1);
	}

	@Test
	void twoQuickPushesReviewOnlyTheLatestCommit() {
		UUID older = push("sha1");
		UUID latest = push("sha2");

		assertThat(pollUntilSettled(latest).status()).isEqualTo(RequestStatus.SUCCEEDED);

		assertThat(request(older).status()).isEqualTo(RequestStatus.SUPERSEDED);
		assertThat(generator.calls).hasValue(1);
		assertThat(github.reviewsOn(PR)).singleElement().asString().contains("sha2");
	}

	@Test
	void aHeadThatMovedBeforeTheFetchCostsNoModelCall() {
		UUID id = push("sha1");
		github.push(PR, "sha2"); // its webhook has not arrived yet

		ReviewRequest superseded = pollUntilSettled(id);

		assertThat(superseded.status()).isEqualTo(RequestStatus.SUPERSEDED);
		assertThat(superseded.lastError()).contains("head moved from sha1 to sha2");
		assertThat(generator.calls).hasValue(0);
		assertThat(jdbc.sql("SELECT status FROM review_runs WHERE id = :id").param("id", superseded.latestRunId()).query(String.class).single())
				.isEqualTo("SUPERSEDED");
	}

	@Test
	void aStopDuringAReviewReleasesTheRequestWithoutCostingAnAttempt() throws Exception {
		UUID id = push("sha1");
		var inTheModel = new CountDownLatch(1);
		generator.onCall = () -> {
			inTheModel.countDown();
			awaitLatch(new CountDownLatch(1)); // until interrupted
		};
		ReviewWorker stopping = startWorker(queue, Duration.ofMillis(200));
		stopping.poll();
		assertThat(inTheModel.await(20, TimeUnit.SECONDS)).isTrue();

		stopping.stop();

		// The interrupted review fails a moment later; wait for its run to say so, then check it did not touch the request.
		await().atMost(Duration.ofSeconds(20)).until(() -> jdbc.sql("SELECT status FROM review_runs WHERE request_id = :id")
				.param("id", id).query(String.class).list().equals(List.of("FAILED")));
		ReviewRequest released = request(id);
		assertThat(released.status()).isEqualTo(RequestStatus.QUEUED);
		assertThat(released.attempts()).isZero();
		assertThat(released.claimId()).isNull();
		stopping.poll();
		assertThat(request(id).status()).as("a stopped worker claims nothing").isEqualTo(RequestStatus.QUEUED);

		generator.onCall = () -> { }; // the restarted app
		assertThat(pollUntilSettled(id).status()).isEqualTo(RequestStatus.SUCCEEDED);
		assertThat(github.reviewsOn(PR)).hasSize(1);
	}

	@Test
	void atMostThreeReviewsRunAtOnce() throws Exception {
		var entered = new CountDownLatch(3);
		var release = new CountDownLatch(1);
		generator.onCall = () -> {
			entered.countDown();
			awaitLatch(release);
		};
		for (int pr = 1; pr <= 5; pr++) {
			github.push(pr, "sha" + pr);
			queue.enqueue(new NewRequest(REPO, pr, "sha" + pr, settings.configVersion()));
		}

		worker.poll();
		assertThat(entered.await(20, TimeUnit.SECONDS)).isTrue();
		worker.poll();

		assertThat(jdbc.sql("SELECT count(*) FROM review_requests WHERE status = 'RUNNING'").query(Integer.class).single()).isEqualTo(3);
		release.countDown();
	}

	private static void awaitLatch(CountDownLatch latch) {
		try {
			latch.await();
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("interrupted", e);
		}
	}
}
