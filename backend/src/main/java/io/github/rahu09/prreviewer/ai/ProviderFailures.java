package io.github.rahu09.prreviewer.ai;

import com.google.genai.errors.ApiException;
import com.google.genai.errors.GenAiIOException;
import com.openai.errors.OpenAIIoException;
import com.openai.errors.OpenAIServiceException;
import io.github.rahu09.prreviewer.review.ReviewGenerationException;
import io.github.rahu09.prreviewer.review.ReviewGenerationException.Kind;
import java.io.IOException;
import org.springframework.ai.retry.TransientAiException;

/**
 * Turns a provider SDK's exception into our own {@link ReviewGenerationException} with a kind and an HTTP status, so
 * SDK types stay in this package. The cause chain is walked because Spring AI wraps the SDK's exception.
 */
final class ProviderFailures {

	private ProviderFailures() {
	}

	static ReviewGenerationException translate(String provider, Throwable failure) {
		String what = "LLM call failed (" + provider + ")";
		for (Throwable t = failure; t != null; t = t.getCause()) {
			switch (t) {
				case ApiException e -> {
					return httpStatus(what, e.code(), failure);
				}
				case OpenAIServiceException e -> {
					return httpStatus(what, e.statusCode(), failure);
				}
				case GenAiIOException _, OpenAIIoException _, IOException _, TransientAiException _ -> {
					return new ReviewGenerationException(what + ": no usable response (" + t.getClass().getSimpleName() + ")", Kind.NO_RESPONSE, 0, failure);
				}
				default -> { }
			}
		}
		return new ReviewGenerationException(what, failure);
	}

	private static ReviewGenerationException httpStatus(String what, int status, Throwable cause) {
		return new ReviewGenerationException(what + ": HTTP " + status, Kind.HTTP_STATUS, status, cause);
	}
}
