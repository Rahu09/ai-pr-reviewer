package io.github.rahu09.prreviewer.queue.api;

import io.github.rahu09.prreviewer.queue.ReviewRequest;
import io.github.rahu09.prreviewer.queue.ReviewRequestRepository;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Look at one queued request, or give a FAILED one another chance. Local/admin only, like all of {@code /api}. */
@RestController
@RequestMapping("/api/requests")
public class RequestController {

	private final ReviewRequestRepository requests;

	public RequestController(ReviewRequestRepository requests) {
		this.requests = requests;
	}

	@GetMapping("/{id}")
	public RequestDetails get(@PathVariable UUID id) {
		return RequestDetails.of(find(id));
	}

	@PostMapping("/{id}/retry")
	public RequestDetails retry(@PathVariable UUID id) {
		if (!requests.requeueFailed(id)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "Request is " + find(id).status() + ", only a FAILED request can be retried");
		}
		return RequestDetails.of(find(id));
	}

	private ReviewRequest find(UUID id) {
		return requests.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No review request " + id));
	}
}
