package io.github.rahu09.prreviewer.knowledge.model;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.rahu09.prreviewer.review.RetrievalMode;
import io.github.rahu09.prreviewer.review.model.Severity;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** ADR-0023: the model sees each rule's severity, and the validator gets the floors by evidence ID. */
class EvidenceSetSeverityTest {

	private static RetrievedChunk chunk(String ruleId, Severity severity) {
		return new RetrievedChunk(UUID.randomUUID(), "docs/x.md", ruleId, ruleId + " Rule", ruleId + " Rule\nBody.", 0.5, severity);
	}

	@Test
	void promptStatesTheSeverityAndTheFloorsAreKeyedByEvidenceId() {
		var kept = List.of(chunk("ARC-05", Severity.HIGH), chunk("API-01", null));
		var evidence = EvidenceSet.of(RetrievalMode.SIMILARITY, "v", "q", kept, kept);

		assertThat(evidence.promptText())
				.contains("[E1] ARC-05 Rule (docs/x.md, severity HIGH)")
				.contains("[E2] API-01 Rule (docs/x.md)\n");
		assertThat(evidence.severities()).containsExactly(java.util.Map.entry("E1", Severity.HIGH));
	}
}
