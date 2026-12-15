package io.github.rahu09.prreviewer.webhook;

import static io.github.rahu09.prreviewer.webhook.WebhookTestData.REPO;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import io.github.rahu09.prreviewer.knowledge.TestKnowledge;
import io.github.rahu09.prreviewer.queue.ReviewRequestRepository;
import io.github.rahu09.prreviewer.review.ReviewLimits;
import io.github.rahu09.prreviewer.review.ReviewSettings;
import io.github.rahu09.prreviewer.webhook.WebhookPayload.Ping;
import io.github.rahu09.prreviewer.webhook.WebhookPayload.Unsupported;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import tools.jackson.databind.json.JsonMapper;

/** Which deliveries start a review, and which are stored and ignored. Fakes for the database, the real decision logic. */
class WebhookServiceTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final Set<String> seenIds = new HashSet<>();
	private final List<WebhookDeliveryRepository.Delivery> stored = new ArrayList<>();
	private final WebhookDeliveryRepository deliveries = delivery -> {
		if (!seenIds.add(delivery.deliveryId())) {
			return false;
		}
		stored.add(delivery);
		return true;
	};
	private final ReviewRequestRepository requests = mock(ReviewRequestRepository.class);
	private final ReviewLimits limits = new ReviewLimits(10, 400, 5, 3, 60_000);
	private final ReviewSettings settings = new ReviewSettings(limits, TestKnowledge.PROPERTIES, (_, _) -> {
		throw new AssertionError("intake never generates");
	});
	private final WebhookService service = new WebhookService(WebhookTestData.properties("s"), deliveries, requests, settings);
	private int counter = 0;

	private WebhookOutcome send(String event, String json) {
		String id = "delivery-" + (++counter);
		return service.handle(id, event, WebhookPayload.parse(event, json.getBytes(java.nio.charset.StandardCharsets.UTF_8), JSON));
	}

	private WebhookOutcome pr(String action, boolean draft, String author, String headRepo, String baseRepo) {
		return send("pull_request", WebhookTestData.pullRequestEvent(action, draft, author, headRepo, baseRepo));
	}

	@Test
	void aTrustedSameRepoPullRequestIsAcceptedStoredAndQueuesOneReview() {
		assertThat(send("pull_request", WebhookTestData.trustedOpened())).isEqualTo(WebhookOutcome.ACCEPTED);

		assertThat(stored).singleElement().satisfies(d -> {
			assertThat(d.outcome()).isEqualTo(WebhookOutcome.ACCEPTED);
			assertThat(d.repo()).isEqualTo(REPO);
			assertThat(d.prNumber()).isEqualTo(1);
			assertThat(d.headSha()).isEqualTo("headsha1");
			assertThat(d.action()).isEqualTo("opened");
		});
		// The durable request, keyed by the current config version, with older commits superseded first.
		InOrder inOrder = inOrder(requests);
		inOrder.verify(requests).supersedeOlder(REPO, 1, "headsha1");
		inOrder.verify(requests).enqueue(new ReviewRequestRepository.NewRequest(REPO, 1, "headsha1", settings.configVersion()));
	}

	@Test
	void newCommitsReopenAndReadyForReviewAreInScope() {
		assertThat(pr("synchronize", false, "Rahu09", REPO, REPO)).isEqualTo(WebhookOutcome.ACCEPTED);
		assertThat(pr("reopened", false, "Rahu09", REPO, REPO)).isEqualTo(WebhookOutcome.ACCEPTED);
		assertThat(pr("ready_for_review", false, "Rahu09", REPO, REPO)).isEqualTo(WebhookOutcome.ACCEPTED);
		verify(requests, times(3)).enqueue(any());
	}

	@Test
	void aForkPullRequestIsStoredAsUntrustedAndNeverReviewed() {
		assertThat(pr("opened", false, "Rahu09", "stranger/order-service-demo", REPO)).isEqualTo(WebhookOutcome.IGNORED_UNTRUSTED);

		assertThat(stored).singleElement().satisfies(d -> assertThat(d.outcome()).isEqualTo(WebhookOutcome.IGNORED_UNTRUSTED));
		verify(requests, never()).enqueue(any());
	}

	@Test
	void aDeletedForkHasNoHeadRepoAndIsUntrusted() {
		assertThat(pr("opened", false, "Rahu09", null, REPO)).isEqualTo(WebhookOutcome.IGNORED_UNTRUSTED);
		verify(requests, never()).enqueue(any());
	}

	@Test
	void anAuthorOutsideTheAllowlistIsUntrustedEvenOnASameRepoBranch() {
		assertThat(pr("opened", false, "someone-else", REPO, REPO)).isEqualTo(WebhookOutcome.IGNORED_UNTRUSTED);
		verify(requests, never()).enqueue(any());
	}

	@Test
	void allowlistAndRepoComparisonsIgnoreCase() {
		assertThat(pr("opened", false, "rahu09", "rahu09/Order-Service-Demo", "RAHU09/order-service-demo")).isEqualTo(WebhookOutcome.ACCEPTED);
	}

	@Test
	void draftsOtherRepositoriesAndUninterestingActionsAreIgnoredWithTheirOwnOutcome() {
		assertThat(pr("opened", true, "Rahu09", REPO, REPO)).isEqualTo(WebhookOutcome.IGNORED_DRAFT);
		assertThat(pr("opened", false, "Rahu09", "Rahu09/other", "Rahu09/other")).isEqualTo(WebhookOutcome.IGNORED_REPO);
		assertThat(pr("labeled", false, "Rahu09", REPO, REPO)).isEqualTo(WebhookOutcome.IGNORED_EVENT);
		assertThat(pr("closed", false, "Rahu09", REPO, REPO)).isEqualTo(WebhookOutcome.IGNORED_EVENT);
		assertThat(stored).hasSize(4);
		verify(requests, never()).enqueue(any());
	}

	@Test
	void aRedeliveryOfTheSameDeliveryIdDoesNothing() {
		var payload = WebhookPayload.parse("pull_request", WebhookTestData.trustedOpened().getBytes(java.nio.charset.StandardCharsets.UTF_8), JSON);

		assertThat(service.handle("same-id", "pull_request", payload)).isEqualTo(WebhookOutcome.ACCEPTED);
		assertThat(service.handle("same-id", "pull_request", payload)).isEqualTo(WebhookOutcome.DUPLICATE);

		assertThat(stored).hasSize(1);
		verify(requests, times(1)).enqueue(any());   // one request, not two
	}

	@Test
	void pingIsAnsweredWithoutStoringAndUnknownEventsAreStoredAsIgnored() {
		assertThat(service.handle("p1", "ping", new Ping())).isEqualTo(WebhookOutcome.PING);
		assertThat(stored).isEmpty();

		assertThat(service.handle("u1", "issues", new Unsupported("issues"))).isEqualTo(WebhookOutcome.IGNORED_EVENT);
		assertThat(stored).singleElement().satisfies(d -> assertThat(d.event()).isEqualTo("issues"));
		verify(requests, never()).enqueue(any());
	}
}
