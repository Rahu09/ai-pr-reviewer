package io.github.rahu09.prreviewer.knowledge;

import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/**
 * Stands in when no embedding model is configured (the test profile, or {@code spring.ai.model.embedding=none}).
 * Retrieval mode NONE never calls it; SIMILARITY fails the run with a message that says what to configure.
 */
@Component
@ConditionalOnExpression("'${spring.ai.model.embedding:none}' != 'transformers'")
public class UnavailableEmbedder implements Embedder {

	@Override
	public List<float[]> embed(List<String> texts) {
		throw new IllegalStateException("SIMILARITY retrieval needs an embedding model: set spring.ai.model.embedding=transformers");
	}

	@Override
	public String modelName() {
		return "none";
	}

	@Override
	public int dimensions() {
		return 0;
	}
}
