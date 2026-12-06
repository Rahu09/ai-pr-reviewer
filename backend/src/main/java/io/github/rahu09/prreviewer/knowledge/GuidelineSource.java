package io.github.rahu09.prreviewer.knowledge;

import io.github.rahu09.prreviewer.github.GitHubClient;
import io.github.rahu09.prreviewer.knowledge.model.GuidelineDocs;
import io.github.rahu09.prreviewer.review.ReviewSnapshot;
import io.github.rahu09.prreviewer.review.model.RunSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/**
 * Where a review's guidelines come from (ADR-0006: the trusted BASE side, never the PR's head).
 * <ul>
 *   <li>PR: the configured guideline files read from GitHub at the PR's base SHA.</li>
 *   <li>FIXTURE and DIFF: the frozen copy in {@code evaluation/datasets/guidelines/}, so evaluation runs are
 *       repeatable and need no network.</li>
 * </ul>
 */
@Component
public class GuidelineSource {

	static final String FROZEN_SHA = "frozen";

	private final GitHubClient github;
	private final KnowledgeProperties properties;

	public GuidelineSource(GitHubClient github, KnowledgeProperties properties) {
		this.github = github;
		this.properties = properties;
	}

	public GuidelineDocs load(RunSource source, ReviewSnapshot snapshot) {
		return switch (source) {
			case PR -> fromGitHub(snapshot);
			case FIXTURE, DIFF -> frozen(snapshot.repo());
		};
	}

	private GuidelineDocs fromGitHub(ReviewSnapshot snapshot) {
		String[] ownerAndName = snapshot.repo().split("/", 2);
		if (ownerAndName.length != 2) {
			throw new IllegalArgumentException("PR repo must be owner/name, was " + snapshot.repo());
		}
		Map<String, String> files = new LinkedHashMap<>();
		for (String path : properties.guidelinePaths()) {
			Optional<String> content = github.getFileContent(ownerAndName[0], ownerAndName[1], path, snapshot.baseSha());
			content.ifPresent(c -> files.put(path, c));
		}
		return new GuidelineDocs(snapshot.repo(), snapshot.baseSha(), files);
	}

	private GuidelineDocs frozen(String repo) {
		Path dir = Path.of(properties.fixtureGuidelinesDir());
		if (!Files.isDirectory(dir)) {
			return new GuidelineDocs(repo, FROZEN_SHA, Map.of());
		}
		try (Stream<Path> paths = Files.list(dir)) {
			Map<String, String> files = new LinkedHashMap<>();
			for (Path p : paths.filter(p -> p.toString().endsWith(".md")).sorted().toList()) {
				files.put("docs/" + p.getFileName(), Files.readString(p, StandardCharsets.UTF_8));
			}
			return new GuidelineDocs(repo, FROZEN_SHA, files);
		}
		catch (IOException e) {
			throw new UncheckedIOException("Cannot read frozen guidelines in " + dir, e);
		}
	}
}
