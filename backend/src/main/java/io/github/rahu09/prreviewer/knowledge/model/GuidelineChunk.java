package io.github.rahu09.prreviewer.knowledge.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * One retrievable piece of a guideline file: usually one rule ({@code ## API-03 ...} section), or part of a long one.
 * {@code content} is exactly the text that is embedded and shown to the model.
 */
public record GuidelineChunk(String sourcePath, String ruleId, String heading, String content, String contentHash) {

	public GuidelineChunk {
		Objects.requireNonNull(sourcePath, "sourcePath");
		Objects.requireNonNull(ruleId, "ruleId");
		Objects.requireNonNull(heading, "heading");
		Objects.requireNonNull(content, "content");
		Objects.requireNonNull(contentHash, "contentHash");
	}

	public static GuidelineChunk of(String sourcePath, String ruleId, String heading, String content) {
		return new GuidelineChunk(sourcePath, ruleId, heading, content, sha256(content));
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
