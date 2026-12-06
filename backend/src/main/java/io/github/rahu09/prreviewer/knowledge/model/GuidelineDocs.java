package io.github.rahu09.prreviewer.knowledge.model;

import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * The guideline markdown files of one repo at one commit: path → content. Read from the BASE branch (trusted,
 * ADR-0006), never from the PR's head. Sorted by path, so chunk positions and the index version are stable.
 */
public record GuidelineDocs(String repo, String sourceSha, Map<String, String> files) {

	public GuidelineDocs {
		Objects.requireNonNull(repo, "repo");
		Objects.requireNonNull(sourceSha, "sourceSha");
		files = java.util.Collections.unmodifiableSortedMap(new TreeMap<>(files));
	}
}
