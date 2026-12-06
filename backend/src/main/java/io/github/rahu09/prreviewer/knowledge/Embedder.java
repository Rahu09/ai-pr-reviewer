package io.github.rahu09.prreviewer.knowledge;

import java.util.List;

/**
 * Text → vector. The production implementation wraps Spring AI's local ONNX model ({@code ai/SpringAiEmbedder});
 * tests use small fakes, so only the RAG integration test loads the real model (pitfalls §2).
 */
public interface Embedder {

	/** One vector per text, in the same order. */
	List<float[]> embed(List<String> texts);

	/** Part of the index version: vectors from different models are never compared. */
	String modelName();

	int dimensions();
}
