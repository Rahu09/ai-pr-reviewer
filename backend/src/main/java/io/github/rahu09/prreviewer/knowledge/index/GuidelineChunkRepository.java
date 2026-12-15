package io.github.rahu09.prreviewer.knowledge.index;

import io.github.rahu09.prreviewer.knowledge.model.GuidelineChunk;
import io.github.rahu09.prreviewer.knowledge.model.RetrievedChunk;
import io.github.rahu09.prreviewer.review.model.Severity;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** {@code guideline_chunks} (V6). Vectors travel as text {@code "[0.1,0.2,...]"} and are cast in SQL (pitfalls §7). */
@Repository
public class GuidelineChunkRepository {

	/** One chunk ready to store: its text, its vector and its position within the index. */
	public record EmbeddedChunk(int position, GuidelineChunk chunk, float[] embedding) {
	}

	private final JdbcClient jdbc;

	public GuidelineChunkRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public boolean exists(String repo, String indexVersion) {
		return jdbc.sql("SELECT EXISTS (SELECT 1 FROM guideline_chunks WHERE repo = :repo AND index_version = :version)")
				.param("repo", repo)
				.param("version", indexVersion)
				.query(Boolean.class)
				.single();
	}

	/**
	 * Stores a whole index in one transaction. If another review stored the same index concurrently, the unique
	 * (repo, index_version, position) makes these inserts no-ops instead of duplicates.
	 *
	 * @return rows actually inserted
	 */
	@Transactional
	public int insert(String repo, String indexVersion, String sourceSha, String embeddingModel, String chunkerVersion, List<EmbeddedChunk> chunks) {
		return chunks.stream().mapToInt(c -> jdbc.sql("""
				INSERT INTO guideline_chunks (id, repo, index_version, position, source_path, rule_id, heading, content,
				                              content_hash, source_sha, embedding, embedding_model, chunker_version, severity)
				VALUES (:id, :repo, :version, :position, :sourcePath, :ruleId, :heading, :content,
				        :contentHash, :sourceSha, CAST(:embedding AS vector), :model, :chunker, :severity)
				ON CONFLICT (repo, index_version, position) DO NOTHING
				""")
				.param("id", UUID.randomUUID())
				.param("repo", repo)
				.param("version", indexVersion)
				.param("position", c.position())
				.param("sourcePath", c.chunk().sourcePath())
				.param("ruleId", c.chunk().ruleId())
				.param("heading", c.chunk().heading())
				.param("content", c.chunk().content())
				.param("contentHash", c.chunk().contentHash())
				.param("sourceSha", sourceSha)
				.param("embedding", vectorLiteral(c.embedding()))
				.param("model", embeddingModel)
				.param("chunker", chunkerVersion)
				.param("severity", c.chunk().severity() == null ? null : c.chunk().severity().name())
				.update()).sum();
	}

	/**
	 * The {@code limit} chunks closest to the query by cosine distance, ONLY within one repo and index version.
	 *
	 * <p>An HNSW scan normally returns its ef_search (40) nearest rows across ALL repos and filters afterwards, so a
	 * repo whose chunks are not among them could get fewer rows than asked for. pgvector 0.8's iterative scan keeps
	 * scanning until the filter is satisfied; {@code SET LOCAL} needs the transaction.
	 */
	@Transactional(readOnly = true)
	public List<RetrievedChunk> nearest(String repo, String indexVersion, float[] query, int limit) {
		jdbc.sql("SET LOCAL hnsw.iterative_scan = strict_order").update();
		return jdbc.sql("""
				SELECT id, source_path, rule_id, heading, content, severity, 1 - (embedding <=> CAST(:q AS vector)) AS similarity
				FROM guideline_chunks
				WHERE repo = :repo AND index_version = :version
				ORDER BY embedding <=> CAST(:q AS vector), position
				LIMIT :limit
				""")
				.param("q", vectorLiteral(query))
				.param("repo", repo)
				.param("version", indexVersion)
				.param("limit", limit)
				.query(GuidelineChunkRepository::chunk)
				.list();
	}

	/**
	 * Every chunk of one index, in position order, for keyword scoring (ADR-0024). No query vector is involved, so
	 * {@code similarity} is 0 here; {@link #scored} gives the real one for the chunks that are kept.
	 */
	public List<RetrievedChunk> all(String repo, String indexVersion) {
		return jdbc.sql("""
				SELECT id, source_path, rule_id, heading, content, severity, 0.0 AS similarity
				FROM guideline_chunks
				WHERE repo = :repo AND index_version = :version
				ORDER BY position
				""")
				.param("repo", repo)
				.param("version", indexVersion)
				.query(GuidelineChunkRepository::chunk)
				.list();
	}

	/** The given chunks of one index with their similarity to {@code query}; IDs outside the index are ignored. */
	public List<RetrievedChunk> scored(String repo, String indexVersion, float[] query, List<UUID> ids) {
		if (ids.isEmpty()) {
			return List.of();
		}
		return jdbc.sql("""
				SELECT id, source_path, rule_id, heading, content, severity, 1 - (embedding <=> CAST(:q AS vector)) AS similarity
				FROM guideline_chunks
				WHERE repo = :repo AND index_version = :version AND id IN (:ids)
				""")
				.param("q", vectorLiteral(query))
				.param("repo", repo)
				.param("version", indexVersion)
				.param("ids", ids)
				.query(GuidelineChunkRepository::chunk)
				.list();
	}

	private static RetrievedChunk chunk(ResultSet rs, int rowNum) throws SQLException {
		return new RetrievedChunk(
				rs.getObject("id", UUID.class),
				rs.getString("source_path"),
				rs.getString("rule_id"),
				rs.getString("heading"),
				rs.getString("content"),
				rs.getDouble("similarity"),
				Severity.parse(rs.getString("severity")).orElse(null));
	}

	static String vectorLiteral(float[] vector) {
		return IntStream.range(0, vector.length)
				.mapToObj(i -> Float.toString(vector[i]))
				.collect(Collectors.joining(",", "[", "]"));
	}
}
