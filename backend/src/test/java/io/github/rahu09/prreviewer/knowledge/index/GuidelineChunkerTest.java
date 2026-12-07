package io.github.rahu09.prreviewer.knowledge.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.rahu09.prreviewer.knowledge.model.GuidelineChunk;
import io.github.rahu09.prreviewer.review.model.Severity;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class GuidelineChunkerTest {

	@Test
	void theFrozenDemoGuidelinesBecomeOneChunkPerRuleWithStableIds() throws IOException {
		List<GuidelineChunk> chunks;
		try (Stream<Path> files = Files.list(Path.of("../evaluation/datasets/guidelines"))) {
			chunks = files.sorted().flatMap(p -> {
				try {
					return GuidelineChunker.chunk("docs/" + p.getFileName(), Files.readString(p)).stream();
				}
				catch (IOException e) {
					throw new java.io.UncheckedIOException(e);
				}
			}).toList();
		}

		assertThat(chunks).extracting(GuidelineChunk::ruleId).doesNotContain("").doesNotHaveDuplicates().hasSize(28) // 21 + the 7 rules of the Chunk 10 full round
				.contains("API-03", "ERR-02", "COD-01", "COD-03", "TST-01", "COD-07", "CON-01", "ERR-06", "ARC-05");
		assertThat(chunks).allSatisfy(c -> {
			assertThat(c.content()).startsWith(c.heading());
			assertThat(c.contentHash()).hasSize(64);
		});
	}

	@Test
	void textBeforeTheFirstSectionIsNotAChunk() {
		var chunks = GuidelineChunker.chunk("docs/x.md", """
				# Title

				Intro paragraph with a | table | that is not a rule.

				## API-01 Use plural nouns
				Paths use plural nouns.
				""");

		assertThat(chunks).singleElement().satisfies(c -> {
			assertThat(c.ruleId()).isEqualTo("API-01");
			assertThat(c.heading()).isEqualTo("API-01 Use plural nouns");
			assertThat(c.content()).isEqualTo("API-01 Use plural nouns\nPaths use plural nouns.");
		});
	}

	@Test
	void aSectionWithoutRuleIdIsKeptWithAnEmptyRuleId() {
		var chunks = GuidelineChunker.chunk("docs/x.md", "## Background\nWhy we do this.\n");

		assertThat(chunks).singleElement().satisfies(c -> assertThat(c.ruleId()).isEmpty());
	}

	@Test
	void aLongSectionIsSplitAndEveryPartRepeatsTheHeading() {
		String sentence = "Every collection endpoint is paginated with page and size parameters. ";
		String body = sentence.repeat(30); // ~2 100 characters, one paragraph
		var chunks = GuidelineChunker.chunk("docs/x.md", "## API-03 Paginate\n" + body);

		assertThat(chunks).hasSizeGreaterThan(1).allSatisfy(c -> {
			assertThat(c.ruleId()).isEqualTo("API-03");
			assertThat(c.content()).startsWith("API-03 Paginate\n");
			assertThat(c.content().length()).isLessThanOrEqualTo("API-03 Paginate\n".length() + GuidelineChunker.MAX_BODY_CHARS);
		});
		String rejoined = String.join(" ", chunks.stream().map(c -> c.content().substring("API-03 Paginate\n".length())).toList());
		assertThat(rejoined.replaceAll("\\s+", " ").strip()).isEqualTo(body.strip());
	}

	@Test
	void theSeverityLineIsMetadataAndIsNeverEmbedded() {
		var tagged = GuidelineChunker.chunk("docs/x.md", "## ERR-02 Never swallow\nSeverity: HIGH\nDo not catch and ignore.\n").getFirst();
		var untagged = GuidelineChunker.chunk("docs/x.md", "## ERR-02 Never swallow\nDo not catch and ignore.\n").getFirst();

		assertThat(tagged.severity()).isEqualTo(Severity.HIGH);
		assertThat(untagged.severity()).isNull();
		// Same embedded text and hash: adding severities cannot change what retrieval finds (ADR-0023).
		assertThat(tagged.content()).isEqualTo(untagged.content()).doesNotContain("Severity");
		assertThat(tagged.contentHash()).isEqualTo(untagged.contentHash());
	}

	@Test
	void anUnknownSeverityOrOneLaterInTheBodyIsNoSeverity() {
		var unknown = GuidelineChunker.chunk("docs/x.md", "## ERR-02 Never swallow\nSeverity: CRITICAL\nDo not catch.\n").getFirst();
		var later = GuidelineChunker.chunk("docs/x.md", "## ERR-02 Never swallow\nDo not catch.\nSeverity: HIGH\n").getFirst();

		assertThat(unknown.severity()).isNull();
		assertThat(unknown.content()).isEqualTo("ERR-02 Never swallow\nDo not catch.");
		assertThat(later.severity()).isNull();
		assertThat(later.content()).contains("Severity: HIGH");
	}

	@Test
	void everyFrozenRuleHasASeverity() throws IOException {
		try (Stream<Path> files = Files.list(Path.of("../evaluation/datasets/guidelines"))) {
			var chunks = files.flatMap(p -> {
				try {
					return GuidelineChunker.chunk(p.getFileName().toString(), Files.readString(p)).stream();
				}
				catch (IOException e) {
					throw new java.io.UncheckedIOException(e);
				}
			}).toList();
			assertThat(chunks).allSatisfy(c -> assertThat(c.severity()).as(c.ruleId()).isNotNull());
			assertThat(chunks).filteredOn(c -> c.ruleId().equals("ARC-05")).allSatisfy(c -> assertThat(c.severity()).isEqualTo(Severity.HIGH));
			assertThat(chunks).filteredOn(c -> c.ruleId().equals("API-01")).allSatisfy(c -> assertThat(c.severity()).isEqualTo(Severity.LOW));
		}
	}

	@Test
	void changingOnlyASeverityChangesTheIndexVersion() {
		var high = GuidelineChunker.chunk("docs/x.md", "## ERR-02 Never swallow\nSeverity: HIGH\nDo not catch.\n");
		var low = GuidelineChunker.chunk("docs/x.md", "## ERR-02 Never swallow\nSeverity: LOW\nDo not catch.\n");

		assertThat(GuidelineIngestor.indexVersion(high, "m", GuidelineChunker.VERSION))
				.isNotEqualTo(GuidelineIngestor.indexVersion(low, "m", GuidelineChunker.VERSION));
	}

	@Test
	void sameContentSameHashAndAnyEditChangesIt() {
		var a = GuidelineChunker.chunk("docs/x.md", "## ERR-02 Never swallow\nDo not catch and ignore.\n").getFirst();
		var b = GuidelineChunker.chunk("docs/x.md", "## ERR-02 Never swallow\nDo not catch and ignore.\n").getFirst();
		var c = GuidelineChunker.chunk("docs/x.md", "## ERR-02 Never swallow\nDo not catch and ignore!\n").getFirst();

		assertThat(a.contentHash()).isEqualTo(b.contentHash()).isNotEqualTo(c.contentHash());
	}
}
