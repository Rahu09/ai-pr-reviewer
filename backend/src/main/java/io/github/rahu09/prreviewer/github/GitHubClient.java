package io.github.rahu09.prreviewer.github;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * GitHub REST calls: reads from Chunk 6, and creating a review from Chunk 7 (the only write). Every method maps HTTP failures to {@link GitHubException} with a message
 * that says what to check, instead of leaking {@code RestClient} exceptions upwards.
 */
@Component
public class GitHubClient {

	private static final String RAW = "application/vnd.github.raw+json";
	private static final String DIFF = "application/vnd.github.diff";
	private static final int REVIEWS_PER_PAGE = 100;
	private static final int MAX_REVIEW_PAGES = 10;

	private final RestClient http;
	private final GitHubTokenProvider tokens;

	public GitHubClient(RestClient.Builder builder, GitHubProperties properties, GitHubTokenProvider tokens) {
		this.http = builder.baseUrl(properties.apiUrl())
				.defaultHeader("X-GitHub-Api-Version", "2022-11-28")
				.defaultHeader(HttpHeaders.USER_AGENT, "ai-pr-reviewer")
				.build();
		this.tokens = tokens;
	}

	public PullRequest getPullRequest(String owner, String repo, int number) {
		return call("pull request " + owner + "/" + repo + "#" + number, () -> http.get()
				.uri(u -> u.pathSegment("repos", owner, repo, "pulls", String.valueOf(number)).build())
				.headers(this::auth)
				.accept(MediaType.parseMediaType("application/vnd.github+json"))
				.retrieve()
				.body(PullRequest.class));
	}

	/**
	 * The diff between two commits (three-dot, like a PR's "Files changed"). Pinned to SHAs, so it cannot change
	 * under us if someone pushes meanwhile; that is why the snapshot uses this instead of {@code /pulls/{n}} + diff.
	 */
	public String getDiff(String owner, String repo, String baseSha, String headSha) {
		return call("diff " + baseSha + "..." + headSha, () -> http.get()
				.uri(u -> u.pathSegment("repos", owner, repo, "compare", baseSha + "..." + headSha).build())
				.headers(this::auth)
				.accept(MediaType.parseMediaType(DIFF))
				.retrieve()
				.body(String.class));
	}

	/** File contents at an exact commit, as raw text. Empty when the file does not exist at that commit. */
	public Optional<String> getFileContent(String owner, String repo, String path, String ref) {
		try {
			String body = call("file " + path + "@" + ref, () -> http.get()
					.uri(u -> u.pathSegment("repos", owner, repo, "contents").pathSegment(path.split("/")).queryParam("ref", ref).build())
					.headers(this::auth)
					.accept(MediaType.parseMediaType(RAW))
					.retrieve()
					.body(String.class));
			return Optional.ofNullable(body);
		}
		catch (GitHubException e) {
			if (e.status() == 404) {
				return Optional.empty();
			}
			throw e;
		}
	}

	/** All reviews on a PR, oldest first (GitHub pages at 100). Needed to find our marker after a lost response. */
	public List<PullRequestReview> listReviews(String owner, String repo, int number) {
		List<PullRequestReview> all = new ArrayList<>();
		// A loop, not a stream: pages are fetched until a short one arrives. Capped, so a runaway PR cannot spin forever.
		for (int page = 1; page <= MAX_REVIEW_PAGES; page++) {
			int pageNumber = page;
			PullRequestReview[] batch = call("reviews of " + owner + "/" + repo + "#" + number, () -> http.get()
					.uri(u -> u.pathSegment("repos", owner, repo, "pulls", String.valueOf(number), "reviews")
							.queryParam("per_page", REVIEWS_PER_PAGE).queryParam("page", pageNumber).build())
					.headers(this::auth)
					.accept(MediaType.parseMediaType("application/vnd.github+json"))
					.retrieve()
					.body(PullRequestReview[].class));
			if (batch == null) {
				break;
			}
			all.addAll(List.of(batch));
			if (batch.length < REVIEWS_PER_PAGE) {
				break;
			}
		}
		return List.copyOf(all);
	}

	/** Creates the review and returns its id. A 422 means one inline location was refused: the caller may retry summary-only. */
	public long createReview(String owner, String repo, int number, ReviewSubmission submission) {
		PullRequestReview created = call("review on " + owner + "/" + repo + "#" + number, () -> http.post()
				.uri(u -> u.pathSegment("repos", owner, repo, "pulls", String.valueOf(number), "reviews").build())
				.headers(this::auth)
				.contentType(MediaType.APPLICATION_JSON)
				.accept(MediaType.parseMediaType("application/vnd.github+json"))
				.body(submission)
				.retrieve()
				.body(PullRequestReview.class));
		if (created == null) {
			throw GitHubException.noResponse("GitHub returned no review for " + owner + "/" + repo + "#" + number, null);
		}
		return created.id();
	}

	private void auth(HttpHeaders headers) {
		headers.setBearerAuth(tokens.token());
	}

	private static <T> T call(String what, java.util.function.Supplier<T> request) {
		try {
			return request.get();
		}
		catch (RestClientResponseException e) {
			int status = e.getStatusCode().value();
			boolean rateLimited = rateLimited(status, e.getResponseHeaders());
			String hint = switch (status) {
				case 401 -> "token rejected (expired or wrong)";
				case 403, 429 -> rateLimited ? "rate limit exceeded" : "no permission (check the token's repository access: Contents read, Pull requests read and write)";
				case 404 -> "not found, or the token cannot see it";
				case 422 -> "GitHub refused the request";
				default -> status >= 500 ? "GitHub is having trouble" : "unexpected response";
			};
			String message = "GitHub " + status + " for " + what + ": " + hint;
			throw rateLimited ? GitHubException.rateLimited(message, status, e) : new GitHubException(message, status, e);
		}
		catch (RestClientException e) {
			// Timeouts and connection failures (ResourceAccessException), or a body that could not be read.
			throw GitHubException.noResponse("No usable response from GitHub for " + what, e);
		}
	}

	/** GitHub also answers 403 for rate limits: the primary one has no requests left, the secondary one says when to retry. */
	private static boolean rateLimited(int status, HttpHeaders headers) {
		return status == 429 || (status == 403 && headers != null
				&& ("0".equals(headers.getFirst("X-RateLimit-Remaining")) || headers.getFirst(HttpHeaders.RETRY_AFTER) != null));
	}
}
