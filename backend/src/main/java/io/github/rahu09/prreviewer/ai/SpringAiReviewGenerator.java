package io.github.rahu09.prreviewer.ai;

import io.github.rahu09.prreviewer.knowledge.model.EvidenceSet;
import io.github.rahu09.prreviewer.review.ReviewGenerationException;
import io.github.rahu09.prreviewer.review.ReviewGenerator;
import io.github.rahu09.prreviewer.review.model.CandidateFindings;
import io.github.rahu09.prreviewer.review.model.GenerationResult;
import io.github.rahu09.prreviewer.review.model.GeneratorIdentity;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;
import tools.jackson.core.JacksonException;

/**
 * Provider-neutral generator: works with whichever {@link ChatModel} Spring AI auto-configured for
 * {@code spring.ai.model.chat} (Gemini or OpenAI, ADR-0018). Absent when the provider is {@code none}
 * (the test profile), where tests supply a stub instead.
 */
@Component
@ConditionalOnExpression("'${spring.ai.model.chat:none}' != 'none'")
public class SpringAiReviewGenerator implements ReviewGenerator {

	static final String PROMPT_VERSION = "review-v4"; // v4: severity per finding, at most 8 (ADR-0023)
	private static final int MAX_ATTEMPTS = 2;
	private static final Logger log = LoggerFactory.getLogger(SpringAiReviewGenerator.class);

	private final ChatClient chatClient;
	private final String provider;
	private final String systemPrompt;
	private final String userTemplate;
	private final GeneratorIdentity identity;

	public SpringAiReviewGenerator(ChatModel chatModel, @Value("${spring.ai.model.chat}") String provider) {
		this.chatClient = ChatClient.create(chatModel);
		this.provider = provider;
		this.systemPrompt = read("prompts/" + PROMPT_VERSION + ".st");
		this.userTemplate = read("prompts/" + PROMPT_VERSION + "-user.st");
		this.identity = new GeneratorIdentity(provider, configuredModel(chatModel), PROMPT_VERSION);
	}

	@Override
	public GeneratorIdentity identity() {
		return identity;
	}

	/** The model from the provider's configured default options (e.g. spring.ai.google.genai.chat.options.model). */
	private static String configuredModel(ChatModel chatModel) {
		var options = chatModel.getDefaultOptions();
		String model = options == null ? null : options.getModel();
		return model == null || model.isBlank() ? "provider-default" : model;
	}

	@Override
	public GenerationResult generate(String annotatedDiff, EvidenceSet evidence) {
		String evidenceText = evidence.promptText();
		RuntimeException lastParseFailure = null;
		for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
			try {
				// Diff and evidence are template VARIABLES, never concatenated: both contain { } (pitfalls §3).
				var response = chatClient.prompt()
						.system(systemPrompt)
						.user(u -> u.text(userTemplate).param("evidence", evidenceText).param("diff", annotatedDiff))
						.call()
						.responseEntity(CandidateFindings.class);
				CandidateFindings findings = response.entity();
				if (findings == null) {
					throw new IllegalStateException("model returned no content");
				}
				return toResult(findings, response.response());
			}
			catch (RuntimeException e) {
				if (!isMalformedOutput(e)) {
					throw ProviderFailures.translate(provider, e);
				}
				lastParseFailure = e;
				log.warn("Malformed model output from {} (attempt {}/{}): {}", provider, attempt, MAX_ATTEMPTS, e.getMessage());
			}
		}
		throw new ReviewGenerationException("Model returned malformed output after " + MAX_ATTEMPTS + " attempts",
				ReviewGenerationException.Kind.MALFORMED_OUTPUT, 0, lastParseFailure);
	}

	private GenerationResult toResult(CandidateFindings findings, ChatResponse response) {
		Usage usage = response.getMetadata().getUsage();
		String model = response.getMetadata().getModel();
		var result = new GenerationResult(findings, provider, model == null || model.isBlank() ? "unknown" : model,
				PROMPT_VERSION, tokens(usage.getPromptTokens()), tokens(usage.getCompletionTokens()));
		log.info("Generated {} candidate findings with {}/{} ({} in, {} out tokens)", findings.findings().size(),
				result.provider(), result.model(), result.inputTokens(), result.outputTokens());
		return result;
	}

	private static int tokens(Integer value) {
		return value == null ? 0 : value;
	}

	/** Our own parse failures are retried; provider/network failures (429, 5xx, auth) are retried by the queue (Chunk 13). */
	private static boolean isMalformedOutput(Throwable e) {
		for (Throwable t = e; t != null; t = t.getCause()) {
			if (t instanceof JacksonException || (t instanceof IllegalStateException && "model returned no content".equals(t.getMessage()))) {
				return true;
			}
		}
		return false;
	}

	private static String read(String path) {
		try (var in = new ClassPathResource(path).getInputStream()) {
			return StreamUtils.copyToString(in, StandardCharsets.UTF_8);
		}
		catch (IOException e) {
			throw new IllegalStateException("Cannot read prompt " + path, e);
		}
	}
}
