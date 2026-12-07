"""Offline tests for run_eval.py's repeat policy (no app, no network). Run: py -3.13 -m unittest evaluation/test_run_eval.py"""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import run_eval  # noqa: E402


class RepeatPolicyTest(unittest.TestCase):

    def test_targeted_repeats_clean_fixtures_and_named_buggy_ones_only(self):
        named = {"purchase-limit-boxed"}
        self.assertEqual(run_eval.runs_for("payment-amount-compareto", "clean", "targeted", 3, named), 3)
        self.assertEqual(run_eval.runs_for("payment-amount-equals", "buggy", "targeted", 3, named), 1)
        self.assertEqual(run_eval.runs_for("purchase-limit-boxed", "buggy", "targeted", 3, named), 3)

    def test_all_repeats_every_fixture(self):
        self.assertEqual(run_eval.runs_for("payment-amount-equals", "buggy", "all", 3, set()), 3)

    def test_the_real_dev_set_halves_the_calls(self):
        ids = run_eval.fixture_ids("dev")
        targeted = sum(run_eval.runs_for(f, run_eval.fixture_kind("dev", f), "targeted", 3, set()) for f in ids)
        everything = sum(run_eval.runs_for(f, run_eval.fixture_kind("dev", f), "all", 3, set()) for f in ids)
        self.assertEqual(everything, 3 * len(ids))
        self.assertLess(targeted, everything * 0.7)


if __name__ == "__main__":
    unittest.main()
