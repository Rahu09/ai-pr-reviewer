add -- Chunk 9: what the guideline ranker decided for a run (PLAN §7, ADR-0007).
-- JSON: ranker (SIMILARITY | JEV), outcome (RANKED | FELL_BACK), the actual Jev model version, the fallback reason,
-- the kept rule IDs, and Jev's raw answer per candidate (expected level, confidence, per-level probabilities, tokens).
-- NULL when no ranker ran (retrieval mode NONE, or no candidates).
ALTER TABLE review_runs ADD COLUMN ranking_decisions jsonb;
