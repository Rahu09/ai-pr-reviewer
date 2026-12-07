package io.github.rahu09.prreviewer.publishing;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.rahu09.prreviewer.context.Side;
import io.github.rahu09.prreviewer.context.location.AllowedLocation;
import io.github.rahu09.prreviewer.publishing.ValidationResult.Publishable;
import io.github.rahu09.prreviewer.publishing.ValidationResult.SummaryOnly;
import io.github.rahu09.prreviewer.review.model.CandidateFinding;
import io.github.rahu09.prreviewer.review.model.Severity;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** ADR-0023: severity, not the model's order, decides which findings become inline comments. */
class FindingSeverityTest {

	private static final List<AllowedLocation> LOCATIONS = IntStream.rangeClosed(1, 15)
			.mapToObj(i -> new AllowedLocation("L" + i, "A.java", i, Side.RIGHT))
			.toList();

	private final FindingValidator validator = new FindingValidator();

	private static CandidateFinding finding(String locationId, String severity, String... evidenceRefs) {
		return new CandidateFinding(locationId, "CORRECTNESS", severity, "Title " + locationId, "Explanation", "Fix", "Test", List.of(evidenceRefs));
	}

	private static List<String> inlineLocations(List<ValidationResult> results) {
		return results.stream().filter(Publishable.class::isInstance).map(r -> ((Publishable) r).location().id()).toList();
	}

	@Test
	void aHighFindingListedLastStillGetsAnInlineSlotOverLowOnes() {
		var candidates = List.of(finding("L1", "LOW"), finding("L2", "LOW"), finding("L3", "LOW"), finding("L4", "LOW"),
				finding("L5", "LOW"), finding("L6", "LOW"), finding("L7", "HIGH"));

		var results = validator.validate(candidates, LOCATIONS, 5);

		// The HIGH one plus the first four LOW ones, in the model's order; the fifth and sixth LOW go to the summary.
		assertThat(inlineLocations(results)).containsExactly("L1", "L2", "L3", "L4", "L7");
		assertThat(results.get(4)).isInstanceOfSatisfying(SummaryOnly.class, s -> {
			assertThat(s.severity()).isEqualTo(Severity.LOW);
			assertThat(s.reason()).contains("inline comment cap of 5 reached (higher-severity findings first)");
		});
		assertThat(results.get(5)).isInstanceOf(SummaryOnly.class);
	}

	@Test
	void mediumOutranksLowWhenTheCapIsReached() {
		var candidates = List.of(finding("L1", "LOW"), finding("L2", "LOW"), finding("L3", "MEDIUM"));

		var results = validator.validate(candidates, LOCATIONS, 2);

		assertThat(inlineLocations(results)).containsExactly("L1", "L3");
		assertThat(results.get(1)).isInstanceOf(SummaryOnly.class);
	}

	@Test
	void highFindingsMayExceedTheCapButNeverTwiceTheCap() {
		var candidates = IntStream.rangeClosed(1, 12).mapToObj(i -> finding("L" + i, "HIGH")).toList();

		var results = validator.validate(candidates, LOCATIONS, 5);

		assertThat(inlineLocations(results)).hasSize(10).first().isEqualTo("L1");
		assertThat(results.subList(10, 12)).allSatisfy(r -> assertThat(r).isInstanceOf(SummaryOnly.class));
	}

	@Test
	void highFindingsLeaveNoRoomForLowerOnesOnceTheyFillTheCap() {
		var candidates = List.of(finding("L1", "MEDIUM"), finding("L2", "HIGH"), finding("L3", "HIGH"));

		var results = validator.validate(candidates, LOCATIONS, 2);

		assertThat(inlineLocations(results)).containsExactly("L2", "L3");
		assertThat(results.getFirst()).isInstanceOf(SummaryOnly.class);
	}

	@Test
	void aCapOfZeroStillPutsNothingInline() {
		var results = validator.validate(List.of(finding("L1", "HIGH")), LOCATIONS, 0);

		assertThat(results).singleElement().isInstanceOf(SummaryOnly.class);
	}

	@Test
	void aCitedRuleRaisesTheModelsSeverityToItsFloor() {
		var results = validator.validate(List.of(finding("L1", "LOW", "E1")), LOCATIONS, 5, Set.of("E1"), Map.of("E1", Severity.HIGH));

		assertThat(results).singleElement().isInstanceOfSatisfying(Publishable.class,
				p -> assertThat(p.severity()).isEqualTo(Severity.HIGH));
	}

	@Test
	void theModelMayRaiseARulesSeverityButTheMostSevereCitedRuleWins() {
		var raised = finding("L1", "HIGH", "E1");
		var twoRules = finding("L2", "LOW", "E1", "[e2]");

		var results = validator.validate(List.of(raised, twoRules), LOCATIONS, 5, Set.of("E1", "E2"),
				Map.of("E1", Severity.LOW, "E2", Severity.MEDIUM));

		assertThat(results).extracting(r -> ((Publishable) r).severity()).containsExactly(Severity.HIGH, Severity.MEDIUM);
	}

	@Test
	void aRuleWithoutASeveritySetsNoFloor() {
		var results = validator.validate(List.of(finding("L1", "LOW", "E1")), LOCATIONS, 5, Set.of("E1"), Map.of());

		assertThat(results).singleElement().isInstanceOfSatisfying(Publishable.class,
				p -> assertThat(p.severity()).isEqualTo(Severity.LOW));
	}

	@Test
	void aMissingOrUnknownSeverityIsMediumAndKeepsTheRawValue() {
		var results = validator.validate(List.of(finding("L1", ""), finding("L2", "critical"), finding("L3", " high ")), LOCATIONS, 5);

		assertThat(results).extracting(r -> ((Publishable) r).severity())
				.containsExactly(Severity.MEDIUM, Severity.MEDIUM, Severity.HIGH);
		assertThat(results.get(1).finding().severity()).isEqualTo("critical");
	}

	@Test
	void summaryOnlyFindingsWithoutALocationKeepTheirSeverity() {
		var results = validator.validate(List.of(finding("", "HIGH")), LOCATIONS, 5);

		assertThat(results).singleElement().isInstanceOfSatisfying(SummaryOnly.class,
				s -> assertThat(s.severity()).isEqualTo(Severity.HIGH));
	}
}
