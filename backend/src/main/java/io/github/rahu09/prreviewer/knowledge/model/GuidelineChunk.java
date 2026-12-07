package io.github.rahu09.prreviewer.knowledge.model;

import io.github.rahu09.prreviewer.review.model.Severity;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * One retrievable piece of a guideline file: usually one rule ({@code ## API-03 ...} section), or part of a long one.
 * {@code content} is exactly the text that is embedded and shown to the model. {@code severity} comes from the rule's
 * {@code Severity:} line (ADR-0023), which is not part of {@code content}; {@code null} when the rule has none.
 */
public record GuidelineChunk(String sourcePath, String ruleId, String heading, String content, String contentHash, Severity severity) {

	public GuidelineChunk {
		Objects.requireNonNull(sourcePath, "sourcePath");
		Objects.requireNonNull(ruleId, "ruleId");
		Objects.requireNonNull(heading, "heading");
		Objects.requireNonNull(content, "content");
		Objects.requireNonNull(contentHash, "contentHash");
	}

	public static GuidelineChunk of(String sourcePath, String ruleId, String heading, String content) {
		return of(sourcePath, ruleId, heading, content, null);
	}

	public static GuidelineChunk of(String sourcePath, String ruleId, String heading, String content, Severity severity) {
		return new GuidelineChunk(sourcePath, ruleId, heading, content, sha256(content), severity);
	}

	public static String sha256(String text) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 is always available", e);
		}
	}
}
