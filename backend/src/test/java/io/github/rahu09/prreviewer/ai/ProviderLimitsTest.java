package io.github.rahu09.prreviewer.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.google.genai.Client;
import com.sun.net.httpserver.HttpServer;
import io.github.rahu09.prreviewer.knowledge.model.EvidenceSet;
import io.github.rahu09.prreviewer.review.ReviewGenerationException;
import io.github.rahu09.prreviewer.review.ReviewGenerationException.Kind;
import io.github.rahu09.prreviewer.review.RetrievalMode;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatAutoConfiguration;
import org.springframework.ai.model.tool.autoconfigure.ToolCallingAutoConfiguration;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * The real provider SDKs against a local server: the queue's lease is only right if a call really ends at its timeout
 * and really is one call. The SDKs' own defaults (no timeout, hidden retries) break both.
 */
@Timeout(60)
class ProviderLimitsTest {

	private final AtomicInteger calls = new AtomicInteger();
	private final CountDownLatch testOver = new CountDownLatch(1);
	private volatile int status; // 0 = never answer
	private HttpServer server;

	@BeforeEach
	void start() throws Exception {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		server.createContext("/", exchange -> {
			exchange.getRequestBody().readAllBytes(); // unread, closing would reset the connection and hide the status
			calls.incrementAndGet();
			if (status == 0) {
				awaitTestEnd();
			}
			byte[] body = "{\"error\":{\"code\":%d,\"message\":\"simulated\",\"status\":\"X\"}}".formatted(status).getBytes();
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(status, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
	}

	@AfterEach
	void stop() {
		testOver.countDown();
		server.stop(0);
	}

	private void awaitTestEnd() {
		try {
			testOver.await();
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private String url() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	private ReviewGenerationException gemini(Duration timeout) {
		Client client = Client.builder().apiKey("fake")
				.httpOptions(GoogleGenAiClientConfiguration.httpOptions(timeout).baseUrl(url()).build()).build();
		return ProviderFailures.translate("google-genai", new RuntimeException("Spring AI wraps it",
				catchThrowable(() -> client.models.generateContent("gemini-x", "hi", null))));
	}

	@Test
	void aGeminiCallThatIsNeverAnsweredEndsAtTheTimeout() {
		long started = System.nanoTime();

		assertThat(gemini(Duration.ofSeconds(1)).kind()).isEqualTo(Kind.NO_RESPONSE);

		assertThat(Duration.ofNanos(System.nanoTime() - started)).isBetween(Duration.ofMillis(900), Duration.ofSeconds(10));
		assertThat(calls).hasValue(1);
	}

	@ParameterizedTest
	@ValueSource(ints = { 403, 429, 503 })
	void aGeminiErrorIsOneCallAndKeepsItsStatus(int status) {
		this.status = status;

		ReviewGenerationException e = gemini(Duration.ofSeconds(10));

		assertThat(e.kind()).isEqualTo(Kind.HTTP_STATUS);
		assertThat(e.status()).isEqualTo(status);
		assertThat(calls).as("no hidden SDK retries").hasValue(1);
	}

	/**
	 * Starts the real auto-configured model with our application.yml. Spring AI 2.0.1 sends a fixed 60 s with every request
	 * and no property changes it; the lease arithmetic relies on that 60, so this test notices when an upgrade changes it.
	 */
	@Test
	void openAiMakesOneCallPerTryAndItsFixedTimeoutIsTheOneTheLeaseAssumes() {
		status = 503;
		new ApplicationContextRunner()
				.withInitializer(new ConfigDataApplicationContextInitializer())
				.withConfiguration(AutoConfigurations.of(ToolCallingAutoConfiguration.class, OpenAiChatAutoConfiguration.class))
				.withPropertyValues("spring.ai.model.chat=openai", "spring.ai.openai.api-key=fake", "spring.ai.openai.base-url=" + url())
				.run(context -> {
					ChatModel model = context.getBean(ChatModel.class);
					var generator = new SpringAiReviewGenerator(model, "openai");

					assertThatThrownBy(() -> generator.generate("+x", EvidenceSet.none(RetrievalMode.NONE)))
							.isInstanceOfSatisfying(ReviewGenerationException.class, e -> assertThat(e.status()).as(e.toString()).isEqualTo(503));

					assertThat(calls).as("no hidden SDK retries").hasValue(1);
					assertThat(((OpenAiChatOptions) model.getDefaultOptions()).getTimeout()).isEqualTo(Duration.ofSeconds(60));
				});
	}
}
