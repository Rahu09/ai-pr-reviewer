-- Chunk 12: the durable review queue (ADR-0021 and its addendum). One row per (repo, PR, head commit, config version):
-- the work item. The worker (Chunk 13) claims QUEUED rows with FOR UPDATE SKIP LOCKED; every write after a claim is
-- fenced by claim_id.
CREATE TABLE review_requests (
    id                uuid        PRIMARY KEY,
    repo              text        NOT NULL,                    -- owner/name
    pr_number         integer     NOT NULL,
    head_sha          text        NOT NULL,
    config_version    text        NOT NULL,                    -- ConfigVersion: prompt, provider, model, limits, retrieval
    status            text        NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'SUPERSEDED', 'SKIPPED')),
    attempts          integer     NOT NULL DEFAULT 0,          -- claims so far; +1 on every claim
    next_attempt_at   timestamptz NOT NULL,                    -- not claimed before this (retry backoff)
    locked_at         timestamptz,                             -- when the current claim began (lease, Chunk 13)
    claim_id          uuid,                                    -- fencing token: new on every claim
    first_claimed_at  timestamptz,                             -- set once; the daily cap counts it (Chunk 13)
    last_error        text,
    latest_run_id     uuid        REFERENCES review_runs (id) ON DELETE SET NULL,
    created_at        timestamptz NOT NULL,
    updated_at        timestamptz NOT NULL,
    UNIQUE (repo, pr_number, head_sha, config_version)
);

-- The database itself refuses a second RUNNING request for one PR. The claim query's NOT EXISTS is not enough under
-- READ COMMITTED: two claims don't see each other's uncommitted RUNNING row (pitfalls §9).
CREATE UNIQUE INDEX review_requests_one_running_per_pr ON review_requests (repo, pr_number) WHERE status = 'RUNNING';

-- The claim looks for due QUEUED rows.
CREATE INDEX review_requests_due_idx ON review_requests (status, next_attempt_at);

ALTER TABLE review_runs
    ADD CONSTRAINT review_runs_request_fk FOREIGN KEY (request_id) REFERENCES review_requests (id) ON DELETE SET NULL;

-- The run's ConfigVersion, written into the publish marker. Null for runs stored before this migration.
ALTER TABLE review_runs ADD COLUMN config_version text;
