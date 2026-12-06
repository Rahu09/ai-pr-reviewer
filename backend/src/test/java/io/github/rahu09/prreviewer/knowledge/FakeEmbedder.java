package io.github.rahu09.prreviewer.knowledge;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Deterministic bag-of-words embedder for database tests: each word adds 1 to a dimension chosen by its hash, then the
 * vector is normalised. Texts sharing words are close, unrelated texts are far. Counts what it was asked to embed, so
 * a test can prove that nothing was embedded twice.
 */
public class FakeEmbedder implements Embedder {

	public static final int DIMENSIONS = 384;

	private final List<String> embedded = new ArrayList<>();

	@Override
	public synchronized List<float[]> embed(List<String> texts) {
		embedded.addAll(texts);
		return texts.stream().map(FakeEmbedder::vector).toList();
	}

	@Override
	public String modelName() {
		return "fake-bow";
	}

	@Override
	public int dimensions() {
		return DIMENSIONS;
	}

	public synchronized int embeddedCount() {
		return embedded.size();
	}

	static float[] vector(String text) {
		float[] v = new float[DIMENSIONS];
		for (String word : text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
			if (!word.isEmpty()) {
				v[Math.floorMod(word.hashCode(), DIMENSIONS)] += 1;
			}
		}
		double norm = 0;
		for (float x : v) {
			norm += x * x;
		}
		norm = norm == 0 ? 1 : Math.sqrt(norm);
		for (int i = 0; i < v.length; i++) {
			v[i] /= (float) norm;
		}
		return v;
	}
}
