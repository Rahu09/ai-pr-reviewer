package io.github.rahu09.prreviewer.review;

/**
 * Which guideline context a review gets (the evaluation variants, PLAN §8). NONE = variant A (no guidelines),
 * SIMILARITY = variant B (vector search + similarity threshold), JEV = variant C (the same candidates ranked by Jev,
 * falling back to similarity when Jev is unavailable; Chunk 9).
 */
public enum RetrievalMode {
	NONE, SIMILARITY, JEV
}
