package io.github.rahu09.prreviewer.publishing;

import io.github.rahu09.prreviewer.context.location.AllowedLocation;
import io.github.rahu09.prreviewer.publishing.ValidationResult.Publishable;
import io.github.rahu09.prreviewer.publishing.ValidationResult.SummaryOnly;
import io.github.rahu09.prreviewer.publishing.ValidationResult.Suppressed;
import io.github.rahu09.prreviewer.review.model.CandidateFinding;
import io.github.rahu09.prreviewer.review.model.Category;
import io.github.rahu09.prreviewer.review.model.Severity;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/**
 * Parse leniently, validate strictly (ADR-0008). Every candidate gets exactly one {@link ValidationResult}, in
 * the same order, so nothing the model said disappears.
 *
 * <p>This proves STRUCTURE (a real location, a known category, required text, no duplicates, the inline cap). It
 * does not prove the claim is true: truth is what the evaluation measures (ADR-0011).
 *
 * <p>Java, not the model, decides which findings become inline comments (ADR-0023): HIGH first (up to twice the cap),
 * then MEDIUM and LOW in what is left of the cap, keeping the model's order within a severity.
 */
@Component
public class FindingValidator {

	/** HIGH findings may exceed the inline cap, but never more than this many times the cap (ADR-0023). */
	static final int HIGH_CEILING_FACTOR = 2;

	/** For runs that supplied no guideline evidence: any evidence ref is then made up. */
	public List<ValidationResult> validate(List<CandidateFinding> candidates, List<AllowedLocation> locations, int maxInlineFindings) {
		return validate(candidates, locations, maxInlineFindings, Set.of(), Map.of());
	}

	/** Evidence without rule severities (no floor). */
	public List<ValidationResult> validate(List<CandidateFinding> candidates, List<AllowedLocation> locations, int maxInlineFindings,
			Set<String> evidenceIds) {
		return validate(candidates, locations, maxInlineFindings, evidenceIds, Map.of());
	}

	/**
	 * @param evidenceIds        the evidence IDs supplied to the model in this run ({@code E1}...); a finding citing any
	 *                           other ID is suppressed, because its grounding was invented (PLAN §6 rule 3)
	 * @param evidenceSeverities the severity of each supplied rule, by evidence ID; a finding citing it is at least that
	 *                           severe (ADR-0023)
	 */
	public List<ValidationResult> validate(List<CandidateFinding> candidates, List<AllowedLocation> locations, int maxInlineFindings,
			Set<String> evidenceIds, Map<String, Severity> evidenceSeverities) {
		Map<String, AllowedLocation> byId = locations.stream()
				.collect(Collectors.toMap(AllowedLocation::id, Function.identity()));

		List<ValidationResult> checked = candidates.stream().map(c -> check(c, byId, evidenceIds, evidenceSeverities)).toList();

		// Same location + same category = the same finding twice: keep the first, suppress the rest.
		Map<String, Publishable> firstPerKey = checked.stream()
				.filter(Publishable.class::isInstance)
				.map(Publishable.class::cast)
				.collect(Collectors.toMap(
						p -> p.location().id() + "|" + p.category(),
						Function.identity(),
						(first, _) -> first,
						LinkedHashMap::new));

		// Records compare by value, so use identity to tell "the winner" from an equal-looking loser.
		Set<Publishable> winners = Collections.newSetFromMap(new IdentityHashMap<>());
		winners.addAll(firstPerKey.values());
		Set<Publishable> inline = Collections.newSetFromMap(new IdentityHashMap<>());
		inline.addAll(chooseInline(List.copyOf(firstPerKey.values()), maxInlineFindings));

		return checked.stream().<ValidationResult>map(r -> switch (r) {
			case Publishable p when !winners.contains(p) -> new Suppressed(p.finding(),
					"duplicate of an earlier finding at %s with category %s".formatted(p.location().id(), p.category()));
			case Publishable p when !inline.contains(p) -> new SummaryOnly(p.finding(), p.category(), p.severity(),
					"inline comment cap of %d reached (higher-severity findings first)".formatted(maxInlineFindings));
			case Publishable p -> p;
			case SummaryOnly s -> s;
			case Suppressed s -> s;
		}).toList();
	}

	/**
	 * HIGH findings go inline up to {@code HIGH_CEILING_FACTOR × cap}; MEDIUM and LOW share what is left of the cap.
	 * The sort is stable, so the model's order still decides within one severity.
	 */
	static List<Publishable> chooseInline(List<Publishable> candidates, int cap) {
		List<Publishable> high = candidates.stream()
				.filter(p -> p.severity() == Severity.HIGH)
				.limit((long) cap * HIGH_CEILING_FACTOR)
				.toList();
		List<Publishable> rest = candidates.stream()
				.filter(p -> p.severity() != Severity.HIGH)
				.sorted(Comparator.comparing(Publishable::severity))
				.limit(Math.max(0, cap - high.size()))
				.toList();
		return Stream.concat(high.stream(), rest.stream()).toList();
	}

	private ValidationResult check(CandidateFinding f, Map<String, AllowedLocation> byId, Set<String> evidenceIds,
			Map<String, Severity> evidenceSeverities) {
		Category category = Category.parse(f.category()).orElse(null);
		if (category == null) {
			return new Suppressed(f, "unknown category '%s'".formatted(f.category()));
		}
		if (f.title().isBlank() || f.explanation().isBlank()) {
			return new Suppressed(f, "missing title or explanation");
		}
		var unknownRef = f.evidenceRefs().stream().filter(ref -> !evidenceIds.contains(normalizeId(ref))).findFirst();
		if (unknownRef.isPresent()) {
			return new Suppressed(f, "unknown evidence ref '%s': not among the guideline passages supplied to this run".formatted(unknownRef.get()));
		}
		Severity severity = severity(f, evidenceSeverities);
		if (f.locationId().isBlank()) {
			return new SummaryOnly(f, category, severity, "no location given: cannot attach to a line");
		}
		AllowedLocation location = byId.get(normalizeId(f.locationId()));
		if (location == null) {
			return new Suppressed(f, "unknown location '%s': not an added line of this change".formatted(f.locationId()));
		}
		return new Publishable(f, category, severity, location);
	}

	/**
	 * The model's severity (MEDIUM when missing or unknown: a lenient parse, the raw value stays stored), raised to the
	 * most severe rule the finding cites. The model can raise a rule's severity, never lower it.
	 */
	static Severity severity(CandidateFinding f, Map<String, Severity> evidenceSeverities) {
		Severity own = Severity.parse(f.severity()).orElse(Severity.DEFAULT);
		return f.evidenceRefs().stream()
				.map(ref -> evidenceSeverities.get(normalizeId(ref)))
				.reduce(own, Severity::atLeast, (a, b) -> a.atLeast(b));
	}

	/** "[L12]", " l12 " and "L12" all mean the same ID (the same for evidence IDs like E1); anything else will not be found. */
	private static String normalizeId(String raw) {
		return raw.replace("[", "").replace("]", "").strip().toUpperCase();
	}
}
