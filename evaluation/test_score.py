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


def record(fixture, variant, kind, findings, expected_rule="API-03", wall=10.0, jev=None, selected=("ARC-03",), outcome="RANKED"):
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
    return {"fixture": fixture, "variant": variant, "wallSeconds": wall, "report": report}


def label(records, fixture, variant, idx, value, matches="", citation_ok=""):
    f = records[(fixture, variant)]["report"]["findings"][idx]
    return score.finding_key(fixture, variant, f), {"label": value, "matches": matches, "citation_ok": citation_ok}


class ScoreTest(unittest.TestCase):

    def setUp(self):
        self.records = {
            ("bug", "B"): record("bug", "B", "buggy", [finding(10, "Verb in path", refs=["E1"])], wall=10, selected=("ARC-03",)),
            ("bug", "C"): record("bug", "C", "buggy", [finding(32, "Not paginated", refs=["E1"]), finding(10, "Verb in path")],
                                 wall=11.5, jev=[1500] * 8, selected=("API-03",)),
            ("clean", "B"): record("clean", "B", "clean", [finding(5, "Nitpick")], wall=9),
            ("clean", "C"): record("clean", "C", "clean", [finding(5, "Suppressed one", status="SUPPRESSED")], wall=10, jev=[1400] * 8),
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
        self.assertEqual(jev["fixtures"], 2)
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
            rows = list(csv.DictReader(path.open(encoding="utf-8")))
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
            rows = list(csv.DictReader(path.open(encoding="utf-8")))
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

    def test_mixed_setups_are_refused(self):
        self.records[("bug", "B")]["report"]["promptVersion"] = "review-v2"
        with self.assertRaises(SystemExit):
            score.check_same_setup(self.records, allow_mixed=False)


if __name__ == "__main__":
    unittest.main()
