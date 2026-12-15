package io.github.rahu09.prreviewer.webhook;

import static io.github.rahu09.prreviewer.webhook.WebhookOutcome.ACCEPTED;
import static io.github.rahu09.prreviewer.webhook.WebhookOutcome.DUPLICATE;
import static io.github.rahu09.prreviewer.webhook.WebhookOutcome.IGNORED_DRAFT;
import static io.github.rahu09.prreviewer.webhook.WebhookOutcome.IGNORED_EVENT;
import static io.github.rahu09.prreviewer.webhook.WebhookOutcome.IGNORED_REPO;
import static io.github.rahu09.prreviewer.webhook.WebhookOutcome.IGNORED_UNTRUSTED;
import static io.github.rahu09.prreviewer.webhook.WebhookOutcome.PING;

import io.github.rahu09.prreviewer.github.PullRequest;
import io.github.rahu09.prreviewer.queue.ReviewRequestRepository;
import io.github.rahu09.prreviewer.queue.ReviewRequestRepository.EnqueueResult;
import io.github.rahu09.prreviewer.queue.ReviewRequestRepository.NewRequest;
import io.github.rahu09.prreviewer.review.ReviewSettings;
import io.github.rahu09.prreviewer.webhook.WebhookPayload.Ping;
import io.github.rahu09.prreviewer.webhook.WebhookPayload.PullRequestEvent;
import io.github.rahu09.prreviewer.webhook.WebhookPayload.Unsupported;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Decides what a verified delivery means: store it once, and queue a review only if it is in scope and trusted
 * (ADR-0019). Intake is ONE transaction (ADR-0021): the delivery row, superseding the PR's older queued commits and the
 * new {@code review_requests} row commit together or not at all, so no accepted work lives only in memory and a failed
 * insert lets GitHub's redelivery try again.
 * The daily cap is counted when the worker claims a request, not here.
 */
@Service
public class WebhookService {

	private static final Logger log = LoggerFactory.getLogger(WebhookService.class);

	private final WebhookProperties properties;
	private final WebhookDeliveryRepository deliveries;
	private final ReviewRequestRepository requests;
	private final ReviewSettings settings;
	private final Clock clock = Clock.systemUTC();

	public WebhookService(WebhookProperties properties, WebhookDeliveryRepository deliveries, ReviewRequestRepository requests,
			ReviewSettings settings) {
		this.properties = properties;
		this.deliveries = deliveries;
		this.requests = requests;
		this.settings = settings;
	}

	@Transactional
	public WebhookOutcome handle(String deliveryId, String eventName, WebhookPayload payload) {
		Instant now = clock.instant();
		return switch (payload) {
			case Ping _ -> PING;
			case Unsupported _ -> store(new Delivery(deliveryId, eventName, null, null, null, null), IGNORED_EVENT, now);
			case PullRequestEvent pr -> handlePullRequest(deliveryId, eventName, pr, now);
		};
	}

	private WebhookOutcome handlePullRequest(String deliveryId, String eventName, PullRequestEvent event, Instant now) {
		String repo = event.repository().fullName();
		PullRequest pr = event.pullRequest();
		WebhookOutcome outcome = classify(event);
		var delivery = new Delivery(deliveryId, eventName, event.action(), repo, pr.number(), pr.head().sha());
		WebhookOutcome stored = store(delivery, outcome, now);
		if (stored == ACCEPTED) {
			enqueue(repo, pr.number(), pr.head().sha());
		}
		return stored;
	}

	/** Same transaction as the delivery row: if either write fails, both roll back. */
	private void enqueue(String repo, int prNumber, String headSha) {
		int superseded = requests.supersedeOlder(repo, prNumber, headSha);
		EnqueueResult result = requests.enqueue(new NewRequest(repo, prNumber, headSha, settings.configVersion()));
		log.info("Review request for {}#{} at {}: {} ({} older queued request(s) superseded)", repo, prNumber, headSha, result, superseded);
	}

	/** Scope and trust only: an untrusted PR never becomes a request. */
	private WebhookOutcome classify(PullRequestEvent event) {
		PullRequest pr = event.pullRequest();
		if (!properties.isAllowedRepo(event.repository().fullName())) {
			return IGNORED_REPO;
		}
		if (!inScope(event.action())) {
			return IGNORED_EVENT;
		}
		if (pr.draft()) {
			return IGNORED_DRAFT;
		}
		if (!sameRepo(pr, event.repository()) || pr.user() == null || !properties.isAllowedAuthor(pr.user().login())) {
			return IGNORED_UNTRUSTED;
		}
		return ACCEPTED;
	}

	/** New commits or a (re)opened, ready PR need a review; everything else (labels, edits, closes...) does not. */
	private static boolean inScope(String action) {
		return switch (action) {
			case "opened", "reopened", "synchronize", "ready_for_review" -> true;
			default -> false;
		};
	}

	/** A fork's head repo differs from the base repo; a deleted fork has no head repo at all, so it is untrusted too. */
	private static boolean sameRepo(PullRequest pr, PullRequest.Repo base) {
		return pr.head().repo() != null && pr.head().repo().fullName() != null && pr.head().repo().fullName().equalsIgnoreCase(base.fullName());
	}

	private WebhookOutcome store(Delivery d, WebhookOutcome outcome, Instant now) {
		boolean isNew = deliveries.recordIfNew(new WebhookDeliveryRepository.Delivery(d.id(), d.event(), d.action(), d.repo(), d.prNumber(), d.headSha(), outcome, now));
		if (!isNew) {
			log.info("Delivery {} was already handled: ignoring the redelivery", d.id());
			return DUPLICATE;
		}
		log.info("Delivery {} ({} {}): {}", d.id(), d.event(), d.action(), outcome);
		return outcome;
	}

	private record Delivery(String id, String event, String action, String repo, Integer prNumber, String headSha) {
	}
}
