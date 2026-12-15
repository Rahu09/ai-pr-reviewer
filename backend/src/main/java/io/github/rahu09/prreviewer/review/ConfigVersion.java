package io.github.rahu09.prreviewer.review;

import io.github.rahu09.prreviewer.review.model.GeneratorIdentity;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * The one definition of "the same review settings" (ADR-0021 addendum). Intake uses it in the queue's unique key
 * (repo, PR, head SHA, config version) and the publisher writes it into the hidden marker, so both agree on what counts
 * as a repeat.
 *
 * <p>It hashes an explicit canonical string, not {@code toString()}: a record's {@code toString} format is not a
 * contract, and the old hash covered the limits only, so a new prompt or model looked like the same review.
 */
public final class ConfigVersion {

	private ConfigVersion() {
	}

	public static String of(GeneratorIdentity generator, ReviewConfig config) {
		return sha256Prefix(canonical(generator, config));
	}

	/** Field order and names are part of the definition: changing them changes every version (and re-reviews commits once). */
	static String canonical(GeneratorIdentity generator, ReviewConfig config) {
		return String.join("|",
				"prompt=" + generator.promptVersion(),
				"provider=" + generator.provider(),
				"model=" + generator.model(),
				"maxJavaFiles=" + config.maxJavaFiles(),
				"maxChangedLines=" + config.maxChangedLines(),
				"maxInlineFindings=" + config.maxInlineFindings(),
				"maxPromptChars=" + config.maxPromptChars(),
				"retrieval=" + config.retrievalMode());
	}

	private static String sha256Prefix(String text) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest, 0, 6);
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 is always available", e);
		}
	}
}
