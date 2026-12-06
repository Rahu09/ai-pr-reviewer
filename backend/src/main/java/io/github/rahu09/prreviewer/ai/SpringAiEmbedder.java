package io.github.rahu09.prreviewer.ai;

import io.github.rahu09.prreviewer.knowledge.Embedder;
import java.util.List;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * The local ONNX model Spring AI configures for {@code spring.ai.model.embedding=transformers} (all-MiniLM-L6-v2,
 * 384 dimensions, ADR-0005). Runs in-process: guideline text never leaves the machine and costs nothing per call.
 * The first use downloads the model into {@code spring.ai.embedding.transformer.cache.directory} (pitfalls §7).
 */
@Component
@ConditionalOnProperty(name = "spring.ai.model.embedding", havingValue = "transformers")
public class SpringAiEmbedder implements Embedder {

	static final String MODEL = "all-MiniLM-L6-v2";
	static final int DIMENSIONS = 384;

	private final EmbeddingModel model;

	public SpringAiEmbedder(EmbeddingModel model) {
		this.model = model;
	}

	@Override
	public List<float[]> embed(List<String> texts) {
		List<float[]> vectors = model.embed(texts);
		if (vectors.size() != texts.size()) {
			throw new IllegalStateException("embedding model returned %d vectors for %d texts".formatted(vectors.size(), texts.size()));
		}
		return vectors;
	}

	@Override
	public String modelName() {
		return MODEL;
	}

	@Override
	public int dimensions() {
		return DIMENSIONS;
	}
}
