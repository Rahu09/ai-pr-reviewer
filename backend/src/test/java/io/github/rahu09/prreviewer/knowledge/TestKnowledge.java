package io.github.rahu09.prreviewer.knowledge;

import io.github.rahu09.prreviewer.review.RetrievalMode;
import java.util.List;

/** Knowledge settings for tests that build the orchestrator by hand: retrieval off by default. */
public final class TestKnowledge {

	public static final KnowledgeProperties PROPERTIES = new KnowledgeProperties(RetrievalMode.NONE, 0.20, 8, 3, 0,
			List.of("docs/engineering-guidelines.md"), "../evaluation/datasets/guidelines");

	private TestKnowledge() {
	}
}
