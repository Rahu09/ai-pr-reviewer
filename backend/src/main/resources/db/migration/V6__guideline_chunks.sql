-- Chunk 8: guideline RAG (ADR-0006). One row per guideline chunk, per repo and index version.
-- The card said V3; V3-V5 were taken by Chunks 6, 7 and 11, so this is V6.
CREATE TABLE guideline_chunks (
    id               uuid PRIMARY KEY,
    repo             text        NOT NULL,     -- retrieval is ALWAYS filtered by repo and index_version
    index_version    text        NOT NULL,     -- hash(content hashes + embedding model + chunker version)
    position         integer     NOT NULL,     -- order within the index (file order, then section order)
    source_path      text        NOT NULL,     -- e.g. docs/api-conventions.md
    rule_id          text        NOT NULL,     -- e.g. API-03; '' for a section without a rule ID
    heading          text        NOT NULL,
    content          text        NOT NULL,     -- heading + body, exactly what was embedded
    content_hash     text        NOT NULL,     -- sha-256 of content
    source_sha       text        NOT NULL,     -- commit the guidelines were read from ('frozen' for fixtures)
    embedding        vector(384) NOT NULL,     -- all-MiniLM-L6-v2
    embedding_model  text        NOT NULL,
    chunker_version  text        NOT NULL,
    created_at       timestamptz NOT NULL DEFAULT now(),
    UNIQUE (repo, index_version, position)     -- two concurrent ingests of the same index: the second inserts nothing
);

-- Cosine distance (<=>) on normalised MiniLM vectors; similarity = 1 - distance.
CREATE INDEX guideline_chunks_embedding_idx ON guideline_chunks USING hnsw (embedding vector_cosine_ops);
CREATE INDEX guideline_chunks_repo_version_idx ON guideline_chunks (repo, index_version);

-- What retrieval did for a run (mode, index version, candidates with similarity, the passages given to the model),
-- so evaluation can compute recall@k and a run can be explained later.
ALTER TABLE review_runs ADD COLUMN retrieval jsonb;

-- The evidence IDs (E1, E2 ...) a finding cites; validated against the run's supplied set.
ALTER TABLE review_findings ADD COLUMN evidence_refs jsonb NOT NULL DEFAULT '[]';

-- A run can now fail while retrieving guidelines. (V2/V3 are applied, so they are never edited.)
ALTER TABLE review_runs DROP CONSTRAINT review_runs_failed_stage_check;
ALTER TABLE review_runs ADD CONSTRAINT review_runs_failed_stage_check
    CHECK (failed_stage IN ('FETCH', 'PARSING', 'RETRIEVAL', 'GENERATION', 'VALIDATION', 'PERSISTENCE'));
