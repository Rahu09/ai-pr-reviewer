package io.github.rahu09.prreviewer.queue.api;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.rahu09.prreviewer.queue.RequestStatus;
import io.github.rahu09.prreviewer.queue.ReviewRequest;
import io.github.rahu09.prreviewer.queue.ReviewRequestRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class RequestControllerTest {

	private final ReviewRequestRepository requests = mock(ReviewRequestRepository.class);
	private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new RequestController(requests)).build();
	private final UUID id = UUID.randomUUID();

	private void stored(RequestStatus status, String error) {
		when(requests.find(id)).thenReturn(Optional.of(new ReviewRequest(id, "Rahu09/order-service-demo", 1, "sha", "v", status, 1,
				Instant.EPOCH, null, UUID.randomUUID(), null, error, null, Instant.EPOCH, Instant.EPOCH)));
	}

	@Test
	void showsTheStateAndTheErrorButNotTheFencingToken() throws Exception {
		stored(RequestStatus.FAILED, "LLM 403");

		mvc.perform(get("/api/requests/" + id)).andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("FAILED"))
				.andExpect(jsonPath("$.lastError").value("LLM 403"))
				.andExpect(jsonPath("$.claimId").doesNotExist());
	}

	@Test
	void retriesAFailedRequestRefusesAnyOtherStateAndDoesNotKnowStrangers() throws Exception {
		stored(RequestStatus.QUEUED, null);
		when(requests.requeueFailed(id)).thenReturn(true);
		mvc.perform(post("/api/requests/" + id + "/retry")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("QUEUED"));

		stored(RequestStatus.RUNNING, null);
		when(requests.requeueFailed(id)).thenReturn(false);
		mvc.perform(post("/api/requests/" + id + "/retry")).andExpect(status().isConflict());

		mvc.perform(post("/api/requests/" + UUID.randomUUID() + "/retry")).andExpect(status().isNotFound());
		mvc.perform(get("/api/requests/" + UUID.randomUUID())).andExpect(status().isNotFound());
	}
}
