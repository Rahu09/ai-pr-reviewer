package io.github.rahu09.prreviewer.review;

import io.github.rahu09.prreviewer.knowledge.KnowledgeProperties;
import org.springframework.stereotype.Component;

/**
 * The settings a review started now would use (application config, no per-request override). The webhook needs the
 * config version BEFORE any review runs, to key the queued request; the orchestrator computes the same value for the run.
 */
@Component
public class ReviewSettings {

	private final ReviewLimits limits;
	private final KnowledgeProperties knowledge;
	private final ReviewGenerator generator;

	public ReviewSettings(ReviewLimits limits, KnowledgeProperties knowledge, ReviewGenerator generator) {
		this.limits = limits;
		this.knowledge = knowledge;
		this.generator = generator;
	}

	public ReviewConfig defaults() {
		return ReviewConfig.from(limits, knowledge.mode());
	}

	public String configVersion() {
		return ConfigVersion.of(generator.identity(), defaults());
	}
}
