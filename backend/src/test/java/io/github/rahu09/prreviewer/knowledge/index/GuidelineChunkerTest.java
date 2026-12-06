package io.github.rahu09.prreviewer.knowledge.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.rahu09.prreviewer.knowledge.model.GuidelineChunk;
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

		assertThat(chunks).extracting(GuidelineChunk::ruleId).doesNotContain("").doesNotHaveDuplicates().hasSize(21)
				.contains("API-03", "ERR-02", "COD-01", "COD-03", "TST-01");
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
	void sameContentSameHashAndAnyEditChangesIt() {
		var a = GuidelineChunker.chunk("docs/x.md", "## ERR-02 Never swallow\nDo not catch and ignore.\n").getFirst();
		var b = GuidelineChunker.chunk("docs/x.md", "## ERR-02 Never swallow\nDo not catch and ignore.\n").getFirst();
		var c = GuidelineChunker.chunk("docs/x.md", "## ERR-02 Never swallow\nDo not catch and ignore!\n").getFirst();

		assertThat(a.contentHash()).isEqualTo(b.contentHash()).isNotEqualTo(c.contentHash());
	}
}
