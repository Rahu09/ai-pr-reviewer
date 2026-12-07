package io.github.rahu09.prreviewer.knowledge.index;

import io.github.rahu09.prreviewer.knowledge.model.GuidelineChunk;
import io.github.rahu09.prreviewer.review.model.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Splits guideline markdown into chunks: one per {@code ## } section, so a chunk is normally one rule with its ID
 * ({@code ## API-03 Collection endpoints must be paginated}). Text before the first {@code ## } (title, intro, file
 * index) is not a rule and is skipped. A section longer than {@link #MAX_BODY_CHARS} is split at paragraph, then
 * sentence boundaries, and every part repeats the heading so it still says which rule it belongs to.
 *
 * <p>A {@code Severity: HIGH} line directly under the heading is the rule's severity (ADR-0023). It is metadata: it is
 * removed from the body, so it is never embedded, and adding it does not change what retrieval finds.
 *
 * <p>Changing how chunks are cut changes what is embedded, so it must change {@link #VERSION}: the version is part
 * of the index version, and a new index is built instead of mixing two chunkings.
 */
public final class GuidelineChunker {

	/** v2: the Severity line is read as metadata (ADR-0023). */
	public static final String VERSION = "md-rule-v2";

	/** all-MiniLM-L6-v2 reads at most 256 word pieces (roughly 1 000 characters of English); the rest would be ignored. */
	static final int MAX_BODY_CHARS = 800;

	private static final Pattern SECTION = Pattern.compile("^##\\s+(.+?)\\s*$");
	private static final Pattern RULE_ID = Pattern.compile("^([A-Z]{2,5}-\\d{2,3})\\b.*");
	private static final Pattern SEVERITY = Pattern.compile("^Severity:\\s*(\\S+)\\s*$");

	private GuidelineChunker() {
	}

	public static List<GuidelineChunk> chunk(String sourcePath, String markdown) {
		List<GuidelineChunk> chunks = new ArrayList<>();
		String heading = null;
		StringBuilder body = new StringBuilder();
		// A plain loop: whether a line belongs to the current section depends on the lines before it (stateful parsing).
		for (String line : markdown.lines().toList()) {
			Matcher m = SECTION.matcher(line);
			if (m.matches()) {
				addSection(chunks, sourcePath, heading, body.toString());
				heading = m.group(1);
				body.setLength(0);
			}
			else if (heading != null) {
				body.append(line).append('\n');
			}
		}
		addSection(chunks, sourcePath, heading, body.toString());
		return List.copyOf(chunks);
	}

	private static void addSection(List<GuidelineChunk> chunks, String sourcePath, String heading, String rawBody) {
		if (heading == null) {
			return;
		}
		Matcher rule = RULE_ID.matcher(heading);
		String ruleId = rule.matches() ? rule.group(1) : "";
		String body = rawBody.strip();
		Severity severity = null;
		Matcher firstLine = SEVERITY.matcher(body.lines().findFirst().orElse(""));
		if (firstLine.matches()) {
			// An unknown level ("Severity: CRITICAL") sets no floor rather than failing the whole index.
			severity = Severity.parse(firstLine.group(1)).orElse(null);
			body = body.lines().skip(1).collect(Collectors.joining("\n")).strip();
		}
		for (String part : split(body)) {
			String content = part.isEmpty() ? heading : heading + "\n" + part;
			chunks.add(GuidelineChunk.of(sourcePath, ruleId, heading, content, severity));
		}
	}

	/** Greedy packing of paragraphs (then sentences) into parts of at most MAX_BODY_CHARS. */
	static List<String> split(String body) {
		if (body.length() <= MAX_BODY_CHARS) {
			return List.of(body);
		}
		List<String> pieces = new ArrayList<>();
		for (String paragraph : body.split("\\n\\s*\\n")) {
			if (paragraph.length() <= MAX_BODY_CHARS) {
				pieces.add(paragraph.strip());
			}
			else {
				for (String sentence : paragraph.split("(?<=[.!?])\\s+")) {
					pieces.add(sentence.strip());
				}
			}
		}
		List<String> parts = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		for (String piece : pieces) {
			if (!current.isEmpty() && current.length() + 1 + piece.length() > MAX_BODY_CHARS) {
				parts.add(current.toString());
				current.setLength(0);
			}
			if (!current.isEmpty()) {
				current.append('\n');
			}
			// A single sentence longer than the limit stays whole: cutting mid-sentence would hurt more than truncation.
			current.append(piece);
		}
		if (!current.isEmpty()) {
			parts.add(current.toString());
		}
		return parts;
	}
}
