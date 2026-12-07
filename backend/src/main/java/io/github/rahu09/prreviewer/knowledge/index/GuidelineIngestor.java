package io.github.rahu09.prreviewer.knowledge.index;

import io.github.rahu09.prreviewer.knowledge.Embedder;
import io.github.rahu09.prreviewer.knowledge.index.GuidelineChunkRepository.EmbeddedChunk;
import io.github.rahu09.prreviewer.knowledge.model.GuidelineChunk;
import io.github.rahu09.prreviewer.knowledge.model.GuidelineDocs;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Gatherers;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Builds a repo's guideline index if it does not exist yet. The index version is a hash of every chunk (path +
 * content hash), the embedding model and the chunker version, so: unchanged guidelines → same version → nothing is
 * embedded again; any edit, a new model or a new chunker → a new version, never a mix of old and new vectors.
 */
@Component
public class GuidelineIngestor {

	/** What ingest did. {@code embedded} is false when the index already existed. */
	public record IndexResult(String indexVersion, int chunks, boolean embedded) {
	}

	static final int BATCH_SIZE = 16;
	private static final Logger log = LoggerFactory.getLogger(GuidelineIngestor.class);

	private final Embedder embedder;
	private final GuidelineChunkRepository repository;

	public GuidelineIngestor(Embedder embedder, GuidelineChunkRepository repository) {
		this.embedder = embedder;
		this.repository = repository;
	}

	public IndexResult ingest(GuidelineDocs docs) {
		List<GuidelineChunk> chunks = docs.files().entrySet().stream()
				.flatMap(e -> GuidelineChunker.chunk(e.getKey(), e.getValue()).stream())
				.toList();
		String version = indexVersion(chunks, embedder.modelName(), GuidelineChunker.VERSION);
		if (chunks.isEmpty() || repository.exists(docs.repo(), version)) {
			return new IndexResult(version, chunks.size(), false);
		}

		// Batches keep one model call bounded; the model is local, so batching is about memory, not rate limits.
		List<float[]> vectors = chunks.stream()
				.gather(Gatherers.windowFixed(BATCH_SIZE))
				.flatMap(batch -> embedder.embed(batch.stream().map(GuidelineChunk::content).toList()).stream())
				.toList();
		List<EmbeddedChunk> rows = IntStream.range(0, chunks.size())
				.mapToObj(i -> new EmbeddedChunk(i, chunks.get(i), vectors.get(i)))
				.toList();
		int inserted = repository.insert(docs.repo(), version, docs.sourceSha(), embedder.modelName(), GuidelineChunker.VERSION, rows);
		log.info("Indexed {} guideline chunks for {} (index {}, {} new rows)", chunks.size(), docs.repo(), version, inserted);
		return new IndexResult(version, chunks.size(), true);
	}

	static String indexVersion(List<GuidelineChunk> chunks, String embeddingModel, String chunkerVersion) {
		String key = chunks.stream()
				.map(c -> c.sourcePath() + ":" + c.contentHash() + (c.severity() == null ? "" : ":" + c.severity()))
				.collect(Collectors.joining("\n", embeddingModel + "\n" + chunkerVersion + "\n", ""));
		return GuidelineChunk.sha256(key).substring(0, 16);
	}
}
