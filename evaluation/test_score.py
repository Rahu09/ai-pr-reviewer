"""Offline tests for score.py: no app, no LLM, no Jev. Run: python -m unittest evaluation/test_score.py -v"""
import csv
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))  # runnable from the repo root too
import score  # noqa: E402

FILE = "src/main/java/x/OrderController.java"


def finding(line, title, status="PUBLISHABLE", refs=None):
    return {"status": status, "reason": None, "locationId": "L1", "path": FILE, "line": line, "side": "RIGHT",
            "category": "GUIDELINE", "title": title, "explanation": "", "suggestedFix": "", "suggestedTest": "",
            "evidenceRefs": refs or []}


def record(fixture, variant, kind, findings, expected_rule="API-03", wall=10.0, jev=None, selected=("ARC-03",), outcome="RANKED", repeat=1):
    expected = [{"file": FILE, "line": 32, "category": "GUIDELINE", "ruleId": expected_rule, "why": ""}] if kind == "buggy" else []
    report = {
        "provider": "google-genai", "model": "m", "promptVersion": "review-v3", "inputTokens": 1000, "outputTokens": 100,
        "allowedLocations": 5, "filesReviewed": ["a"], "filesSkipped": [], "findings": findings,
        "retrieval": {"mode": {"A": "NONE", "B": "SIMILARITY", "C": "JEV"}[variant],
                      "selected": [{"evidenceId": f"E{i + 1}", "ruleId": r} for i, r in enumerate(selected)],
                      "candidates": [{"ruleId": r} for r in (*selected, expected_rule)]},
        "ranking": None if variant == "A" else {"outcome": outcome, "decisions": [{"inputTokens": t} for t in (jev or [])]},
        "expected": {"kind": kind, "expectedFindings": expected, "expectedRuleIds": [expected_rule] if kind == "buggy" else []},
    }
    return {"fixture": fixture, "variant": variant, "repeat": repeat, "wallSeconds": wall, "report": report}


def label(records, fixture, variant, idx, value, matches="", citation_ok=""):
    f = records[(fixture, variant, 1)]["report"]["findings"][idx]
    return score.finding_key(fixture, variant, f), {"label": value, "matches": matches, "citation_ok": citation_ok}


class ScoreTest(unittest.TestCase):

    def setUp(self):
        self.records = {
            ("bug", "B", 1): record("bug", "B", "buggy", [finding(10, "Verb in path", refs=["E1"])], wall=10, selected=("ARC-03",)),
            ("bug", "C", 1): record("bug", "C", "buggy", [finding(32, "Not paginated", refs=["E1"]), finding(10, "Verb in path")],
                                 wall=11.5, jev=[1500] * 8, selected=("API-03",)),
            ("clean", "B", 1): record("clean", "B", "clean", [finding(5, "Nitpick")], wall=9),
            ("clean", "C", 1): record("clean", "C", "clean", [finding(5, "Suppressed one", status="SUPPRESSED")], wall=10, jev=[1400] * 8),
        }
        self.labels = dict([
            label(self.records, "bug", "B", 0, "TP", citation_ok="N"),
            label(self.records, "bug", "C", 0, "TP", matches="API-03", citation_ok="Y"),
            label(self.records, "bug", "C", 1, "TP"),
            label(self.records, "clean", "B", 0, "FP"),
        ])

    def test_precision_recall_and_clean_fp_rate_use_labels(self):
        b = score.variant_metrics("B", self.records, self.labels)
        c = score.variant_metrics("C", self.records, self.labels)
        self.assertEqual((b["tp"], b["fp"]), (1, 1))
        self.assertEqual(b["precision"], 0.5)
        self.assertEqual(b["recall"], 0.0)  # the TP in B is correct but not the expected finding
        self.assertEqual(b["clean_fp_rate"], 1.0)
        self.assertEqual(c["precision"], 1.0)
        self.assertEqual(c["recall"], 1.0)
        self.assertEqual(c["clean_fp_rate"], 0.0)
        self.assertEqual(c["suppressed"], 1)
        self.assertEqual(c["citation_ok"], 1.0)
        self.assertEqual(b["citation_ok"], 0.0)

    def test_retrieval_recall_needs_no_labels(self):
        b = score.variant_metrics("B", self.records, {})
        c = score.variant_metrics("C", self.records, {})
        self.assertEqual(b["recall_at_3"], 0.0)
        self.assertEqual(c["recall_at_3"], 1.0)
        self.assertEqual(b["recall_at_8"], 1.0)
        self.assertEqual(b["unlabelled"], 2)

    def test_jev_cost_vs_gain(self):
        jev = score.jev_cost_vs_gain(self.records, self.labels)
        self.assertEqual((jev["fixtures"], jev["runs"]), (2, 2))
        self.assertEqual(jev["jev_tokens_per_review"], (8 * 1500 + 8 * 1400) / 2)
        self.assertAlmostEqual(jev["extra_seconds"], 1.25)
        self.assertEqual((jev["gained"], jev["lost"], jev["net"]), (1, 0, 1))
        self.assertEqual((jev["fp_b"], jev["fp_c"], jev["fp_removed"]), (1, 0, 1))
        self.assertEqual(jev["jev_tokens_per_extra_tp"], 8 * 1500 + 8 * 1400)

    def test_no_net_gain_has_no_tokens_per_tp(self):
        jev = score.jev_cost_vs_gain(self.records, {})
        self.assertEqual(jev["net"], 0)
        self.assertIsNone(jev["jev_tokens_per_extra_tp"])
        self.assertEqual(jev["unlabelled"], 4)  # 1 + 2 + 1 reported; the suppressed one is not

    def test_prepare_keeps_existing_labels_and_skips_suppressed(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "adjudication.csv"
            total, labelled = score.prepare(self.records, path)
            self.assertEqual((total, labelled), (4, 0))  # the suppressed finding is not a row
            rows = list(csv.DictReader(path.read_text(encoding="utf-8").splitlines()))
            rows[0]["label"], rows[0]["note"] = "TP", "kept"
            with path.open("w", newline="", encoding="utf-8") as f:
                w = csv.DictWriter(f, fieldnames=score.COLUMNS)
                w.writeheader()
                w.writerows(rows)
            total, labelled = score.prepare(self.records, path)
            self.assertEqual((total, labelled), (4, 1))
            self.assertEqual(score.read_adjudication(path)[rows[0]["key"]]["note"], "kept")

    def test_draft_labels_count_as_unlabelled_until_confirmed(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "adjudication.csv"
            score.prepare(self.records, path)
            rows = list(csv.DictReader(path.read_text(encoding="utf-8").splitlines()))
            for r in rows:
                r["label"], r["note"] = "TP", "[draft] looks right"
            rows[0]["note"] = "confirmed by owner"
            with path.open("w", newline="", encoding="utf-8") as f:
                w = csv.DictWriter(f, fieldnames=score.COLUMNS)
                w.writeheader()
                w.writerows(rows)
            labels = score.read_adjudication(path)
            self.assertEqual(sum(1 for r in labels.values() if r["label"] == "TP"), 1)
            self.assertEqual(score.prepare(self.records, path), (4, 1))  # drafts survive prepare, still not counted
            self.assertTrue(score.read_adjudication(path, include_drafts=True)[rows[1]["key"]]["note"].startswith("[draft]"))

    def test_auto_hint_and_cited_rules(self):
        rows = {(r["fixture"], r["variant"], r["title"]): r for r in score.rows_for(self.records)}
        self.assertEqual(rows[("bug", "C", "Not paginated")]["auto_hint"], "near expected API-03 (line 32)")
        self.assertEqual(rows[("bug", "C", "Not paginated")]["cited_rules"], "E1=API-03")
        self.assertEqual(rows[("bug", "B", "Verb in path")]["auto_hint"], "")

    def test_a_finding_repeated_word_for_word_is_one_row_and_counts_in_every_repeat(self):
        again = record("bug", "C", "buggy", [finding(32, "Not paginated", refs=["E1"])], jev=[1500] * 8, selected=("API-03",), repeat=2)
        missed = record("bug", "C", "buggy", [], jev=[1500] * 8, selected=("API-03",), repeat=3)
        self.records[("bug", "C", 2)] = again
        self.records[("bug", "C", 3)] = missed
        rows = [r for r in score.rows_for(self.records) if r["fixture"] == "bug" and r["variant"] == "C"]
        self.assertEqual([(r["title"], r["repeats"]) for r in rows], [("Not paginated", "1 2"), ("Verb in path", "1")])
        c = score.variant_metrics("C", self.records, self.labels)
        self.assertEqual((c["expected_hit"], c["expected_total"]), (2, 3))  # caught in repeats 1 and 2, missed in 3
        self.assertEqual(c["recall_range"], (0.0, 1.0))

    def test_sign_test(self):
        self.assertIsNone(score.sign_test(0, 0))
        self.assertEqual(score.sign_test(1, 0), 1.0)  # one win proves nothing
        self.assertAlmostEqual(score.sign_test(6, 0), 2 / 64)  # six wins, no losses: p ≈ 0.03
        self.assertAlmostEqual(score.sign_test(5, 1), 2 * 7 / 64)

    def test_paired_comparison_counts_fixtures_where_one_variant_catches_more(self):
        p = score.paired(self.records, self.labels, "B", "C")
        self.assertEqual((p["fixtures"], p["wins"], p["losses"], p["ties"]), (1, ["bug"], [], 0))

    def test_cost_counts_llm_and_jev_tokens(self):
        report = self.records[("bug", "C", 1)]["report"]  # 1000 in, 100 out, 8 x 1500 Jev
        prices = {"llm_in": 1.0, "llm_out": 4.0, "jev_in": 0.05}
        self.assertAlmostEqual(score.cost_usd(report, prices), (1000 * 1.0 + 100 * 4.0 + 12000 * 0.05) / 1e6)

    def test_load_results_reads_repeats_from_file_names(self):
        with tempfile.TemporaryDirectory() as tmp:
            old_root = score.ROOT
            score.ROOT = Path(tmp)
            try:
                folder = Path(tmp) / "results" / "r9" / "cache" / "dev"
                folder.mkdir(parents=True)
                for name, rep in (("bug__B__r1.json", 1), ("bug__B__r2.json", 2)):
                    rec = record("bug", "B", "buggy", [])
                    del rec["repeat"]
                    (folder / name).write_text(score.json.dumps(rec), encoding="utf-8")
                self.assertEqual(sorted(score.load_results("dev", "r9")), [("bug", "B", 1), ("bug", "B", 2)])
            finally:
                score.ROOT = old_root

    def test_mixed_setups_are_refused(self):
        self.records[("bug", "B", 1)]["report"]["promptVersion"] = "review-v2"
        with self.assertRaises(SystemExit):
            score.check_same_setup(self.records, allow_mixed=False)

    def test_severity_metrics_catch_a_high_bug_left_in_the_summary(self):
        def severe(f, final, raw):
            return {**f, "severity": final, "modelSeverity": raw}
        records = {
            ("bug", "C", 1): record("bug", "C", "buggy", [severe(finding(32, "Not paginated", status="SUMMARY_ONLY"), "MEDIUM", "medium"),
                                                          severe(finding(5, "Noise"), "HIGH", "HIGH")]),
            ("bug", "C", 2): record("bug", "C", "buggy", [severe(finding(32, "Unbounded list"), "HIGH", "LOW")], repeat=2),
        }
        for rec in records.values():
            rec["report"]["expected"]["expectedFindings"][0]["severity"] = "HIGH"
        labels = {
            score.finding_key("bug", "C", records[("bug", "C", 1)]["report"]["findings"][0]): {"label": "TP", "matches": "API-03"},
            score.finding_key("bug", "C", records[("bug", "C", 1)]["report"]["findings"][1]): {"label": "FP", "matches": ""},
            score.finding_key("bug", "C", records[("bug", "C", 2)]["report"]["findings"][0]): {"label": "TP", "matches": "API-03"},
        }
        s = score.severity_metrics("C", records, labels)
        self.assertEqual((s["high_found"], s["high_summary_only"]), (2, 1))  # repeat 1 found it, but only in the summary
        self.assertEqual((s["agree"], s["judged"]), (0.5, 2))                # MEDIUM was wrong, HIGH (the floor) right
        self.assertEqual(s["model_agree"], 0.0)                              # the model said medium, then LOW
        self.assertEqual(s["fp_high"], 1)
        self.assertEqual((s["floor_tp"], s["floor_fp"]), (1, 0))             # repeat 2: LOW raised to HIGH, and right

    def test_runs_without_severity_take_the_answer_key_from_the_fixture_on_disk(self):
        rec = record("payment-amount-equals", "C", "buggy", [], expected_rule="COD-02")
        rec["set"] = "dev"
        self.assertEqual(score.expected_severities(rec), {"COD-02": "HIGH"})

    def test_repeat_stability_reports_only_groups_that_ran_more_than_once(self):
        second = record("clean", "B", "clean", [], repeat=2)
        self.records[("clean", "B", 2)] = second
        stable = score.repeat_stability(self.records, self.labels)
        self.assertEqual(stable["groups"], 1)
        self.assertEqual(stable["hits_changed"], [])
        self.assertEqual(stable["fp_changed"], [("clean", "B")])  # 1 FP in repeat 1, none in repeat 2

    def test_precision_on_buggy_fixtures_and_clean_noise_are_kept_apart(self):
        split = score.split_by_kind("B", self.records, self.labels)
        self.assertEqual((split["buggy_tp"], split["buggy_fp"], split["buggy_precision"]), (1, 0, 1.0))
        self.assertEqual((split["clean_fp"], split["clean_runs"], split["fp_per_clean_run"]), (1, 1, 1.0))

    def test_buggy_fixtures_where_variants_disagree_are_suggested_for_repeats(self):
        self.assertEqual(score.repeat_suggestions(self.records, self.labels), ["bug"])  # C caught it, B did not

    def test_stages_show_where_the_expected_rule_is_lost_and_whether_the_bug_was_found_anyway(self):
        b = score.stage_metrics("B", self.records, self.labels)
        c = score.stage_metrics("C", self.records, self.labels)
        self.assertEqual((b["expected"], b["not_candidate"], b["dropped"], b["kept"]), (1, 0, 1, 0))  # API-03: candidate, not kept
        self.assertEqual((b["found"], b["kept_not_found"]), (0, 0))
        self.assertEqual((c["kept"], c["found_kept"], c["found_without_rule"]), (1, 1, 0))

    def test_a_bug_found_without_its_rule_is_counted_as_such(self):
        rec = record("bug", "C", "buggy", [finding(32, "Not paginated")], selected=("ERR-03",))
        rec["report"]["retrieval"]["candidates"] = [{"ruleId": "ERR-03"}]  # API-03 never became a candidate
        records = {("bug", "C", 1): rec}
        labels = dict([label(records, "bug", "C", 0, "TP", matches="API-03")])
        s = score.stage_metrics("C", records, labels)
        self.assertEqual((s["not_candidate"], s["found"], s["found_without_rule"]), (1, 1, 1))

    def test_variant_a_has_no_retrieval_stages(self):
        records = {("bug", "A", 1): record("bug", "A", "buggy", [])}
        self.assertIsNone(score.stage_metrics("A", records, {}))


if __name__ == "__main__":
    unittest.main()
