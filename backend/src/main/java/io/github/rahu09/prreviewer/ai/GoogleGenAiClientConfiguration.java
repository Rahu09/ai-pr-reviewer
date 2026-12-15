package io.github.rahu09.prreviewer.ai;

import com.google.genai.Client;
import com.google.genai.types.HttpOptions;
import com.google.genai.types.HttpRetryOptions;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The Gemini client with explicit limits. Spring AI 2.0 has no property for either, and the SDK's defaults are no
 * timeout and 5 hidden attempts, which would make the queue's lease a guess (Chunk 13). Spring AI's own client bean
 * backs off when this one exists.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "spring.ai.model.chat", havingValue = "google-genai")
class GoogleGenAiClientConfiguration {

	@Bean
	Client googleGenAiClient(@Value("${spring.ai.google.genai.api-key}") String apiKey, @Value("${reviewer.llm.timeout}") Duration timeout) {
		return Client.builder().apiKey(apiKey).httpOptions(httpOptions(timeout).build()).build();
	}

	/** The timeout covers the whole call; one attempt, because the queue does the retrying. */
	static HttpOptions.Builder httpOptions(Duration timeout) {
		return HttpOptions.builder()
				.timeout(Math.toIntExact(timeout.toMillis()))
				.retryOptions(HttpRetryOptions.builder().attempts(1).build());
	}
}
