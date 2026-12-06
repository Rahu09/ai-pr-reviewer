package io.github.rahu09.prreviewer.review;

/**
 * Which guideline context a review gets (the evaluation variants, PLAN §8). NONE = variant A (no guidelines),
 * SIMILARITY = variant B (vector search + similarity threshold). Chunk 9 adds JEV.
 */
public enum RetrievalMode {
	NONE, SIMILARITY
}
