"""Score the cached dry-run results against the owner's labels (Chunk 10, PLAN §8, ADR-0011).

Usage:
    python evaluation/score.py prepare                 # create / update the round's adjudication CSV (labels kept)
    python evaluation/score.py                         # metrics table -> stdout and results/<round>/score-<set>-<date>.md
    python evaluation/score.py --set heldout
    python evaluation/score.py --round lite            # the first, one-run evaluation (results/cache, adjudication.csv)
    python evaluation/score.py compare --base full:C --new v4:C   # one round's variant against another's (ADR-0023)

Rounds: "lite" is the first evaluation (10 dev fixtures, one run each, 21 guidelines); its files keep their original
places. Every later round lives under results/<round>/ and is labelled in adjudication-<round>-<set>.csv. A round has one
frozen guideline set, so its runs are comparable with each other and not with another round.

Repeats: run_eval.py --repeats N runs every (fixture, variant) N times. One adjudication row covers a finding that
comes back word for word in several repeats (the key has no repeat in it); the "repeats" column lists where it was
seen. Metrics pool all runs, and the per-repeat range shows how much a single run can swing.

Ground truth is the owner's manual labels, never another model's verdict. One row per finding that would reach the PR
(PUBLISHABLE or SUMMARY_ONLY); SUPPRESSED findings never reach anyone and are only counted. Columns the owner fills in:
    label        TP = correct and worth a reviewer's time; FP = wrong, not useful, or a duplicate of another row
                 of the same run
    matches      for a TP that IS one of the fixture's expected findings: that finding's rule id (e.g. API-03);
                 blank for a correct finding the answer key doesn't list (it counts for precision, not recall)
    citation_ok  only when cited_rules is not empty: Y if the cited guideline really supports the comment, else N
    note         why, in a few words (required when you overrule auto_hint)
auto_hint is a heuristic to speed labeling up (same file, line within ±3 of an expected finding). It is NOT a label.
A row whose note starts with "[draft]" is a proposal (e.g. drafted by the assistant): it counts as UNLABELLED until the
owner checks it and removes the "[draft]" tag. Only confirmed rows are ground truth (ADR-0011).

Metrics are computed from labeled rows only; anything unlabelled is reported, never guessed. Retrieval, token, cost and
latency numbers need no labels. Standard library only.
"""
import argparse
import csv
import datetime as dt
import hashlib
import json
import math
import re
import sys
from pathlib import Path

ROOT = Path(__file__).parent
ADJUDICATION = ROOT / "adjudication.csv"
COLUMNS = ["key", "fixture", "kind", "variant", "repeats", "status", "file", "line", "category", "severity", "title", "cited_rules",
           "auto_hint", "label", "matches", "citation_ok", "note"]
OWNER_COLUMNS = ["label", "matches", "citation_ok", "note"]
REPORTED = {"PUBLISHABLE", "SUMMARY_ONLY"}
VARIANT_ORDER = ["A", "B", "C"]
LINE_TOLERANCE = 3
LEGACY_ROUND = "lite"
CACHE_NAME = re.compile(r"^(?P<fixture>.+?)__(?P<variant>[A-Z])(?:__r(?P<repeat>\d+))?\.json$")

# USD per million tokens. Defaults from public price listings in December 2026 (Gemini 3.8 Flash introductory rate,
# TypeSafe Jev): check the providers' own pages before quoting a cost; override with --price-*.
PRICES = {"llm_in": 0.75, "llm_out": 3.75, "jev_in": 0.042}


# ---------- loading ----------

def round_dir(round_name: str) -> Path:
    return ROOT / "results" if round_name == LEGACY_ROUND else ROOT / "results" / round_name


def adjudication_path(round_name: str, dataset: str = "dev") -> Path:
    """One CSV per round and set: prepare rewrites the whole file, so dev and held-out rows must not share one."""
    return ADJUDICATION if round_name == LEGACY_ROUND else ROOT / f"adjudication-{round_name}-{dataset}.csv"


def load_results(dataset: str, round_name: str = LEGACY_ROUND) -> dict[tuple[str, str, int], dict]:
    """(fixture, variant, repeat) -> cached run record written by run_eval.py. A file without __rN is repeat 1."""
    folder = round_dir(round_name) / "cache" / dataset
    records = {}
    for path in sorted(folder.glob("*__*.json")) if folder.exists() else []:
        name = CACHE_NAME.match(path.name)
        if not name:
            continue
        record = json.loads(path.read_text(encoding="utf-8"))
        repeat = int(record.get("repeat") or name["repeat"] or 1)
        records[(record["fixture"], record["variant"], repeat)] = record
    return records


def check_same_setup(records: dict, allow_mixed: bool) -> None:
    """PLAN §8: variants differ in retrieval only. Refuse to score runs made with different models or prompts."""
    setups = {(r["report"]["provider"], r["report"]["model"], r["report"]["promptVersion"]) for r in records.values()}
    if len(setups) > 1 and not allow_mixed:
        sys.exit(f"results mix several model/prompt setups {sorted(setups)}; rerun with --fresh or pass --allow-mixed")


def repeats_of(records: dict) -> list[int]:
    return sorted({rep for _, _, rep in records})


# ---------- adjudication rows ----------

def finding_key(fixture: str, variant: str, f: dict) -> str:
    """Stable across re-runs and repeats: the same finding, word for word, is judged once."""
    raw = "|".join([fixture, variant, f["status"], f.get("path") or "", str(f.get("line") or ""), f.get("title") or ""])
    return hashlib.sha1(raw.encode()).hexdigest()[:12]


def cited_rules(report: dict, refs: list[str]) -> str:
    """Translate E1… into the rule ids that were actually supplied in that run."""
    by_id = {h["evidenceId"]: h["ruleId"] for h in (report.get("retrieval") or {}).get("selected", [])}
    return " ".join(f"{r}={by_id.get(r, '?')}" for r in refs or [])


def auto_hint(f: dict, expected: list[dict]) -> str:
    for e in expected:
        if f.get("path") == e["file"] and f.get("line") is not None and abs(f["line"] - e["line"]) <= LINE_TOLERANCE:
            return f"near expected {e['ruleId']} (line {e['line']})"
    return ""


def rows_for(records: dict) -> list[dict]:
    rows: dict[str, dict] = {}
    for (fixture, variant, repeat), record in sorted(records.items()):
        report = record["report"]
        expected = report["expected"]["expectedFindings"] if report.get("expected") else []
        for f in report["findings"]:
            if f["status"] not in REPORTED:
                continue
            key = finding_key(fixture, variant, f)
            if key in rows:
                seen = rows[key]["repeats"].split()
                if str(repeat) not in seen:
                    rows[key]["repeats"] = " ".join([*seen, str(repeat)])
                continue
            rows[key] = {
                "key": key, "fixture": fixture, "kind": report["expected"]["kind"], "variant": variant,
                "repeats": str(repeat), "status": f["status"], "file": (f.get("path") or "").rsplit("/", 1)[-1],
                "line": f.get("line") or "", "category": f.get("category") or "", "severity": f.get("severity") or "",
                "title": f.get("title") or "",
                "cited_rules": cited_rules(report, f.get("evidenceRefs")), "auto_hint": auto_hint(f, expected),
                "label": "", "matches": "", "citation_ok": "", "note": ""}
    return list(rows.values())


DRAFT = "[draft]"


def read_adjudication(path: Path = ADJUDICATION, include_drafts: bool = False) -> dict[str, dict]:
    """Labels by key. A row whose note starts with [draft] is a proposal the owner has not confirmed yet: it is
    returned with its label blanked (so it counts as unlabelled), unless include_drafts (used by prepare, to keep it)."""
    if not path.exists():
        return {}
    with path.open(newline="", encoding="utf-8") as f:
        rows = {row["key"]: row for row in csv.DictReader(f)}
    if not include_drafts:
        for row in rows.values():
            if row.get("note", "").lstrip().lower().startswith(DRAFT):
                row.update(label="", matches="", citation_ok="")
    return rows


def prepare(records: dict, path: Path = ADJUDICATION) -> tuple[int, int]:
    """Write one row per reported finding; owner columns of rows that already exist are kept. Returns (rows, labeled)."""
    existing = read_adjudication(path, include_drafts=True)
    rows = rows_for(records)
    for row in rows:
        old = existing.get(row["key"])
        if old:
            row.update({c: old.get(c, "") for c in OWNER_COLUMNS})
    with path.open("w", newline="", encoding="utf-8") as f:
        writer = csv.DictWriter(f, fieldnames=COLUMNS)
        writer.writeheader()
        writer.writerows(rows)
    return len(rows), sum(1 for r in rows if r["label"] and not r["note"].lstrip().lower().startswith(DRAFT))


# ---------- metrics ----------

def ratio(num: float, den: float) -> float | None:
    return num / den if den else None


def mean(values: list[float]) -> float | None:
    return sum(values) / len(values) if values else None


def jev_tokens(report: dict) -> int:
    return sum(d.get("inputTokens", 0) for d in (report.get("ranking") or {}).get("decisions", []))


def cost_usd(report: dict, prices: dict = PRICES) -> float:
    """Provider cost of one review: LLM input and output, plus Jev input (Jev output is free)."""
    return (report["inputTokens"] * prices["llm_in"] + report["outputTokens"] * prices["llm_out"]
            + jev_tokens(report) * prices["jev_in"]) / 1_000_000


def matched_expected(fixture: str, variant: str, report: dict, labels: dict) -> set[str]:
    """Expected rule ids of this fixture that a TP of this run matches."""
    wanted = {e["ruleId"] for e in report["expected"]["expectedFindings"]}
    hits = set()
    for f in report["findings"]:
        if f["status"] in REPORTED:
            row = labels.get(finding_key(fixture, variant, f))
            if row and row["label"].upper() == "TP" and row["matches"].strip() in wanted:
                hits.add(row["matches"].strip())
    return hits


def stage_metrics(variant: str, records: dict, labels: dict) -> dict | None:
    """Where each expected rule of a buggy run is lost (journal 10c): not a candidate, dropped by the ranker, or kept
    in the prompt; and whether the bug was found anyway. Recall@8 alone can rise without any finding changing (c1).
    None for variant A, which retrieves nothing."""
    runs = [(fx, r) for fx, _, r in runs_of(variant, records)
            if r["report"]["expected"]["kind"] == "buggy" and r["report"].get("retrieval", {}).get("mode") not in (None, "NONE")]
    if not runs:
        return None
    s = {"expected": 0, "not_candidate": 0, "dropped": 0, "kept": 0, "found": 0, "found_kept": 0, "found_without_rule": 0,
         "kept_not_found": 0, "unlabelled": 0}
    for fx, r in runs:
        report = r["report"]
        candidates = {c["ruleId"] for c in report["retrieval"].get("candidates", [])}
        kept = {c["ruleId"] for c in report["retrieval"].get("selected", [])}
        found = matched_expected(fx, variant, report, labels)
        s["unlabelled"] += sum(1 for f in report["findings"]
                               if f["status"] in REPORTED and finding_key(fx, variant, f) not in labels)
        for rule in (e["ruleId"] for e in report["expected"]["expectedFindings"]):
            s["expected"] += 1
            stage = "kept" if rule in kept else "dropped" if rule in candidates else "not_candidate"
            s[stage] += 1
            if rule in found:
                s["found"] += 1
                s["found_kept" if stage == "kept" else "found_without_rule"] += 1
            elif stage == "kept":
                s["kept_not_found"] += 1
    return s


def stage_lines(records: dict, labels: dict, variants: list[str]) -> list[str]:
    stages = [(v, stage_metrics(v, records, labels)) for v in variants]
    stages = [(v, s) for v, s in stages if s]
    if not stages:
        return []
    lines = ["", "## Where expected rules are lost (buggy runs)", "",
             "| stage | " + " | ".join(v for v, _ in stages) + " |", "|---|" + "---|" * len(stages)]
    for name, key in (("expected rules", "expected"), ("not among the candidates", "not_candidate"),
                      ("candidate, dropped by the ranker", "dropped"), ("kept in the prompt", "kept"),
                      ("bug found, rule kept", "found_kept"), ("bug found without its rule in the prompt", "found_without_rule"),
                      ("rule kept, bug not found", "kept_not_found")):
        lines.append(f"| {name} | " + " | ".join(str(s[key]) for _, s in stages) + " |")
    lines.append("Read top-down: a retrieval change only helps if rules move from the first two rows into \"kept\", and "
                 "only matters if that turns \"bug not found\" into \"found\".")
    return lines


def runs_of(variant: str, records: dict) -> list[tuple[str, int, dict]]:
    return [(fx, rep, r) for (fx, v, rep), r in sorted(records.items()) if v == variant]


def variant_metrics(variant: str, records: dict, labels: dict, prices: dict = PRICES) -> dict:
    runs = runs_of(variant, records)
    tp = fp = unlabelled = suppressed = cites_ok = cites_bad = 0
    clean_with_fp = clean = 0
    expected_total = expected_hit = 0
    recall3 = recall8 = with_rules = 0
    per_repeat: dict[int, list[int]] = {}  # repeat -> [expected hit, expected total, tp, fp]
    for fixture, repeat, record in runs:
        report = record["report"]
        meta = report["expected"]
        run_tp = run_fp = 0
        for f in report["findings"]:
            if f["status"] not in REPORTED:
                suppressed += 1
                continue
            row = labels.get(finding_key(fixture, variant, f))
            label = (row or {}).get("label", "").upper()
            if label == "TP":
                run_tp += 1
            elif label == "FP":
                run_fp += 1
            else:
                unlabelled += 1
            ok = (row or {}).get("citation_ok", "").upper()
            cites_ok += ok == "Y"
            cites_bad += ok == "N"
        tp += run_tp
        fp += run_fp
        if meta["kind"] == "clean":
            clean += 1
            clean_with_fp += run_fp > 0
        hit = len(matched_expected(fixture, variant, report, labels))
        expected_total += len(meta["expectedFindings"])
        expected_hit += hit
        bucket = per_repeat.setdefault(repeat, [0, 0, 0, 0])
        bucket[0] += hit
        bucket[1] += len(meta["expectedFindings"])
        bucket[2] += run_tp
        bucket[3] += run_fp
        rules = set(meta.get("expectedRuleIds") or [])
        retrieval = report.get("retrieval") or {}
        if rules and retrieval.get("mode") != "NONE":
            with_rules += 1
            recall3 += bool(rules & {h["ruleId"] for h in retrieval.get("selected", [])})
            recall8 += bool(rules & {h["ruleId"] for h in retrieval.get("candidates", [])})
    reports = [r["report"] for _, _, r in runs]
    reviewed = sum(len(r["filesReviewed"]) for r in reports)
    skipped = sum(len(r["filesSkipped"]) for r in reports)
    recalls = [ratio(b[0], b[1]) for b in per_repeat.values() if b[1]]
    precisions = [ratio(b[2], b[2] + b[3]) for b in per_repeat.values() if b[2] + b[3]]
    return {
        "variant": variant, "runs": len(runs), "repeats": len(per_repeat), "reported": tp + fp + unlabelled,
        "unlabelled": unlabelled, "suppressed": suppressed, "tp": tp, "fp": fp,
        "precision": ratio(tp, tp + fp), "precision_range": (min(precisions), max(precisions)) if len(precisions) > 1 else None,
        "recall": ratio(expected_hit, expected_total), "expected_hit": expected_hit, "expected_total": expected_total,
        "recall_range": (min(recalls), max(recalls)) if len(recalls) > 1 else None,
        "clean_fp_rate": ratio(clean_with_fp, clean), "clean": clean,
        "citation_ok": ratio(cites_ok, cites_ok + cites_bad), "citations": cites_ok + cites_bad,
        "recall_at_3": ratio(recall3, with_rules), "recall_at_8": ratio(recall8, with_rules),
        "llm_in": mean([r["inputTokens"] for r in reports]), "llm_out": mean([r["outputTokens"] for r in reports]),
        "jev_in": mean([jev_tokens(r) for r in reports]) if variant == "C" else None,
        "cost": mean([cost_usd(r, prices) for r in reports]),
        "seconds": mean([r["wallSeconds"] for _, _, r in runs]), "skipped_pct": ratio(skipped, reviewed + skipped),
        "fallbacks": sum(1 for r in reports if (r.get("ranking") or {}).get("outcome") == "FELL_BACK"),
    }


def sign_test(wins: int, losses: int) -> float | None:
    """Two-sided exact sign test: how likely a split at least this uneven is if neither side is really better."""
    n = wins + losses
    if n == 0:
        return None
    tail = sum(math.comb(n, k) for k in range(min(wins, losses) + 1)) / 2 ** n
    return min(1.0, 2 * tail)


def hit_rates(variant: str, records: dict, labels: dict) -> dict[str, float]:
    """Buggy fixture -> share of its expected findings this variant caught, over all repeats."""
    hits: dict[str, list[int]] = {}
    for fixture, _, record in runs_of(variant, records):
        report = record["report"]
        expected = len(report["expected"]["expectedFindings"])
        if expected:
            h = hits.setdefault(fixture, [0, 0])
            h[0] += len(matched_expected(fixture, variant, report, labels))
            h[1] += expected
    return {fx: h[0] / h[1] for fx, h in hits.items()}


def paired(records: dict, labels: dict, x: str, y: str) -> dict | None:
    """Per buggy fixture, does y catch the expected finding more often than x? Wins/losses/ties and a sign test."""
    rx, ry = hit_rates(x, records, labels), hit_rates(y, records, labels)
    common = sorted(set(rx) & set(ry))
    if not common:
        return None
    wins = [fx for fx in common if ry[fx] > rx[fx]]
    losses = [fx for fx in common if ry[fx] < rx[fx]]
    return {"x": x, "y": y, "fixtures": len(common), "wins": wins, "losses": losses,
            "ties": len(common) - len(wins) - len(losses), "p": sign_test(len(wins), len(losses))}


def jev_cost_vs_gain(records: dict, labels: dict, prices: dict = PRICES) -> dict | None:
    """PLAN §8: what C (Jev) costs and what it buys, relative to B, on the (fixture, repeat) runs both variants made."""
    common = sorted({(fx, rep) for fx, v, rep in records if v == "B"} & {(fx, rep) for fx, v, rep in records if v == "C"})
    if not common:
        return None
    b = {k: records[(k[0], "B", k[1])] for k in common}
    c = {k: records[(k[0], "C", k[1])] for k in common}
    gained = lost = fp_b = fp_c = unlabelled = 0
    for k in common:
        fx = k[0]
        hit_b = matched_expected(fx, "B", b[k]["report"], labels)
        hit_c = matched_expected(fx, "C", c[k]["report"], labels)
        gained += len(hit_c - hit_b)
        lost += len(hit_b - hit_c)
        for variant, rec in (("B", b[k]), ("C", c[k])):
            for f in rec["report"]["findings"]:
                if f["status"] in REPORTED:
                    label = labels.get(finding_key(fx, variant, f), {}).get("label", "").upper()
                    unlabelled += label not in ("TP", "FP")
                    if label == "FP":
                        fp_b += variant == "B"
                        fp_c += variant == "C"
    jev_total = sum(jev_tokens(r["report"]) for r in c.values())
    extra_cost = sum(cost_usd(c[k]["report"], prices) - cost_usd(b[k]["report"], prices) for k in common)
    net = gained - lost
    return {
        "fixtures": len({fx for fx, _ in common}), "runs": len(common), "unlabelled": unlabelled,
        "jev_tokens_per_review": jev_total / len(common),
        "extra_seconds": mean([c[k]["wallSeconds"] - b[k]["wallSeconds"] for k in common]),
        "fallback_rate": sum((r["report"].get("ranking") or {}).get("outcome") == "FELL_BACK" for r in c.values()) / len(common),
        "llm_in_b": mean([r["report"]["inputTokens"] for r in b.values()]),
        "llm_in_c": mean([r["report"]["inputTokens"] for r in c.values()]),
        "extra_cost_per_review": extra_cost / len(common),
        "gained": gained, "lost": lost, "net": net, "fp_b": fp_b, "fp_c": fp_c, "fp_removed": fp_b - fp_c,
        "jev_tokens_per_extra_tp": jev_total / net if net > 0 else None,
        "usd_per_extra_tp": extra_cost / net if net > 0 else None,
    }


# ---------- severity (ADR-0023) and repeats ----------

SEVERITIES = ("HIGH", "MEDIUM", "LOW")


def expected_severities(record: dict) -> dict[str, str]:
    """Expected rule id -> severity. Runs made before ADR-0023 carry no severity in their answer key, so it is read
    from the fixture's current fixture.json (the answer key's severity does not depend on the prompt)."""
    expected = record["report"]["expected"]["expectedFindings"]
    if expected and all(e.get("severity") for e in expected):
        return {e["ruleId"]: e["severity"] for e in expected}
    path = ROOT / "datasets" / record.get("set", "dev") / record["fixture"] / "fixture.json"
    if not path.exists():
        return {}
    meta = json.loads(path.read_text(encoding="utf-8"))
    return {e["ruleId"]: e.get("severity", "") for e in meta["expectedFindings"]}


def severity_metrics(variant: str, records: dict, labels: dict) -> dict:
    """How well severity ordering works, from the owner's labels and the answer key:
    - high_summary_only: HIGH expected bugs that were found but only made the summary (target 0)
    - agree / model_agree: final and raw model severity of the matching TP finding vs the answer key
    - fp_high: false positives the reviewer called HIGH (loud wrong comments)"""
    high_found = high_summary_only = agree = judged = model_agree = model_judged = fp_high = 0
    floor_tp = floor_fp = 0  # findings whose severity a cited rule raised, by label
    for fixture, _, record in runs_of(variant, records):
        report = record["report"]
        wanted = expected_severities(record)
        by_rule: dict[str, list[dict]] = {}
        for f in report["findings"]:
            if f["status"] not in REPORTED:
                continue
            row = labels.get(finding_key(fixture, variant, f)) or {}
            label = row.get("label", "").upper()
            if label == "FP" and (f.get("severity") or "") == "HIGH":
                fp_high += 1
            raised = f.get("severity") and f.get("modelSeverity", "").strip().upper() in SEVERITIES                 and f["severity"] != f["modelSeverity"].strip().upper()
            floor_tp += bool(raised) and label == "TP"
            floor_fp += bool(raised) and label == "FP"
            rule = row.get("matches", "").strip()
            if label == "TP" and rule in wanted:
                by_rule.setdefault(rule, []).append(f)
        for rule, found in by_rule.items():
            if wanted[rule] == "HIGH":
                high_found += 1
                high_summary_only += all(f["status"] != "PUBLISHABLE" for f in found)
            final = [f.get("severity") for f in found if f.get("severity")]
            if final:
                judged += 1
                agree += wanted[rule] in final
            raw = [(f.get("modelSeverity") or "").strip().upper() for f in found if "modelSeverity" in f]
            if raw:
                model_judged += 1
                model_agree += wanted[rule] in raw
    return {"variant": variant, "high_found": high_found, "high_summary_only": high_summary_only,
            "agree": ratio(agree, judged), "judged": judged, "model_agree": ratio(model_agree, model_judged),
            "model_judged": model_judged, "fp_high": fp_high, "floor_tp": floor_tp, "floor_fp": floor_fp}


def repeat_stability(records: dict, labels: dict) -> dict:
    """Did repeating a (fixture, variant) change anything? Expected hits and the FP count, per group with >1 run."""
    groups: dict[tuple[str, str], list[tuple[frozenset, int]]] = {}
    for (fixture, variant, _), record in sorted(records.items()):
        report = record["report"]
        fps = sum(1 for f in report["findings"] if f["status"] in REPORTED
                  and (labels.get(finding_key(fixture, variant, f)) or {}).get("label", "").upper() == "FP")
        groups.setdefault((fixture, variant), []).append((frozenset(matched_expected(fixture, variant, report, labels)), fps))
    repeated = {k: v for k, v in groups.items() if len(v) > 1}
    hits_changed = sorted(k for k, v in repeated.items() if len({h for h, _ in v}) > 1)
    fp_changed = sorted(k for k, v in repeated.items() if len({n for _, n in v}) > 1)
    return {"groups": len(repeated), "hits_changed": hits_changed, "fp_changed": fp_changed}


def repeat_suggestions(records: dict, labels: dict) -> list[str]:
    """Buggy fixtures that ran once per variant but where the variants disagree: worth repeating next round."""
    variants = sorted({v for _, v, _ in records})
    rates = {v: hit_rates(v, records, labels) for v in variants}
    runs = {}
    for fx, v, _ in records:
        runs[(fx, v)] = runs.get((fx, v), 0) + 1
    out = []
    for fx in sorted(set().union(*(r.keys() for r in rates.values()))):
        seen = {round(rates[v][fx], 3) for v in variants if fx in rates[v]}
        if len(seen) > 1 and all(runs.get((fx, v), 0) < 2 for v in variants if fx in rates[v]):
            out.append(fx)
    return out


# ---------- output ----------

def fmt(value, kind: str = "pct") -> str:
    if value is None:
        return "–"
    if kind == "pct":
        return f"{value:.0%}"
    if kind == "int":
        return f"{value:,.0f}"
    if kind == "usd":
        return f"${value:.5f}"
    if kind == "num2":
        return f"{value:.2f}"
    return f"{value:.1f}"


def per_fixture_table(records: dict, labels: dict, variants: list[str]) -> list[str]:
    rates = {v: hit_rates(v, records, labels) for v in variants}
    fixtures = sorted(set().union(*(r.keys() for r in rates.values())))
    reps = len(repeats_of(records))
    lines = ["", f"## Expected findings caught per buggy fixture (share of {reps} run(s))", "",
             "| buggy fixture | " + " | ".join(variants) + " |", "|---|" + "---|" * len(variants)]
    for fx in fixtures:
        lines.append(f"| {fx} | " + " | ".join(fmt(rates[v].get(fx)) for v in variants) + " |")
    return lines


def severity_lines(records: dict, labels: dict, variants: list[str]) -> list[str]:
    """Only for runs that report a severity (prompt review-v4 and later)."""
    if not any("severity" in f for r in records.values() for f in r["report"]["findings"]):
        return []
    sev = [severity_metrics(v, records, labels) for v in variants]
    lines = ["", "## Severity (ADR-0023)", "", "| metric | " + " | ".join(variants) + " |", "|---|" + "---|" * len(variants)]
    lines.append("| HIGH expected bugs found, but only in the summary (target 0) | "
                 + " | ".join(f"{s['high_summary_only']} of {s['high_found']}" for s in sev) + " |")
    lines.append("| final severity = answer key | " + " | ".join(f"{fmt(s['agree'])} of {s['judged']}" for s in sev) + " |")
    lines.append("| model's own severity = answer key | " + " | ".join(f"{fmt(s['model_agree'])} of {s['model_judged']}" for s in sev) + " |")
    lines.append("| false positives marked HIGH | " + " | ".join(str(s["fp_high"]) for s in sev) + " |")
    lines.append("| severity raised by a cited rule's floor: correct / wrong findings | "
                 + " | ".join(f"{s['floor_tp']} / {s['floor_fp']}" for s in sev) + " |")
    return lines


def repeat_lines(records: dict, labels: dict) -> list[str]:
    stable = repeat_stability(records, labels)
    lines = ["", "## Did repeats change anything?", ""]
    if stable["groups"]:
        names = lambda ks: ", ".join(f"{fx}/{v}" for fx, v in ks) or "none"
        lines += [f"Of {stable['groups']} fixture/variant groups run more than once, expected hits changed in "
                  f"{len(stable['hits_changed'])} ({names(stable['hits_changed'])}) and the false-positive count in "
                  f"{len(stable['fp_changed'])} ({names(stable['fp_changed'])})."]
    else:
        lines.append("No fixture was run more than once.")
    suggest = repeat_suggestions(records, labels)
    if suggest:
        lines += ["", "Ran once, but the variants disagree: repeat these next round (`run_eval.py --repeat-fixtures "
                  + ",".join(suggest) + "`)."]
    return lines


def markdown(dataset: str, records: dict, metrics: list[dict], jev: dict | None, labels: dict | None = None,
             round_name: str = LEGACY_ROUND) -> str:
    labels = labels or {}
    first = next(iter(records.values()))["report"]
    reps = len(repeats_of(records))
    lines = [f"# Evaluation results — round {round_name}, {dataset} set, {dt.date.today().isoformat()}", "",
             f"Model `{first['provider']}/{first['model']}`, prompt `{first['promptVersion']}`, {reps} run(s) per "
             "fixture and variant. Precision, recall, clean FP rate and citation correctness use the owner's labels "
             "only; with several repeats they pool every run, and the range shows the lowest and highest single repeat.", "",
             "| metric | " + " | ".join(m["variant"] for m in metrics) + " |",
             "|---|" + "---|" * len(metrics)]

    def row(name, key, kind="pct", extra=None, needs_labels=False):
        cells = []
        for m in metrics:
            if needs_labels and m["unlabelled"]:
                cells.append(f"pending ({m['unlabelled']} unlabelled)")
                continue
            cell = fmt(m[key], kind)
            if extra and m[key] is not None:
                cell += f" ({extra(m)})"
            cells.append(cell)
        lines.append(f"| {name} | " + " | ".join(cells) + " |")

    def spread(m, key):
        r = m.get(key)
        return f"; repeats {fmt(r[0])}–{fmt(r[1])}" if r else ""

    row("runs", "runs", "int")
    row("findings reported (unlabelled)", "reported", "int", lambda m: f"{m['unlabelled']}")
    row("finding precision", "precision", extra=lambda m: f"{m['tp']}/{m['tp'] + m['fp']}{spread(m, 'precision_range')}", needs_labels=True)
    row("finding recall", "recall", extra=lambda m: f"{m['expected_hit']}/{m['expected_total']}{spread(m, 'recall_range')}", needs_labels=True)
    row("clean-case FP rate", "clean_fp_rate", extra=lambda m: f"of {m['clean']} clean runs", needs_labels=True)
    row("citation correctness", "citation_ok", extra=lambda m: f"{m['citations']} cited", needs_labels=True)
    row("retrieval recall@3 (rule in prompt)", "recall_at_3")
    row("retrieval recall@8 (rule in candidates)", "recall_at_8")
    row("suppressed by the validator", "suppressed", "int")
    row("LLM input tokens / review", "llm_in", "int")
    row("LLM output tokens / review", "llm_out", "int")
    row("Jev input tokens / review", "jev_in", "int")
    row("provider cost / review (USD)", "cost", "usd")
    row("latency / review (s, wall)", "seconds", "num")
    row("files skipped", "skipped_pct")
    row("Jev fallbacks", "fallbacks", "int")

    variants = [m["variant"] for m in metrics]
    pending = any(m["unlabelled"] for m in metrics)
    if not pending:
        lines += per_fixture_table(records, labels, variants)
        comparisons = [p for p in (paired(records, labels, x, y) for x, y in (("A", "B"), ("B", "C"), ("A", "C"))) if p]
        if comparisons:
            lines += ["", "## Paired comparison per buggy fixture (sign test)", "",
                      "| comparison | fixtures | second better | first better | tie | p (two-sided) |", "|---|---|---|---|---|---|"]
            for p in comparisons:
                p_value = "–" if p["p"] is None else f"{p['p']:.2f}"
                lines.append(f"| {p['x']} → {p['y']} | {p['fixtures']} | {len(p['wins'])} ({', '.join(p['wins']) or '–'}) | "
                             f"{len(p['losses'])} ({', '.join(p['losses']) or '–'}) | {p['ties']} | {p_value} |")
            lines.append("p is the chance of a split at least this uneven if neither variant is really better; "
                         "below 0.05 is the usual bar, and ties carry no information.")
        lines += stage_lines(records, labels, variants) + severity_lines(records, labels, variants) + repeat_lines(records, labels)

    if jev:
        if jev["unlabelled"]:
            verdict = "pending: label the adjudication CSV first"
        elif jev["jev_tokens_per_extra_tp"] is not None:
            verdict = (f"{fmt(jev['jev_tokens_per_extra_tp'], 'int')} Jev tokens "
                       f"({fmt(jev['usd_per_extra_tp'], 'usd')}) per extra correct finding")
        else:
            verdict = "no net gain in correct findings: Jev only adds cost here"
        lines += ["", "## Jev cost vs gain (C vs B, PLAN §8)", "",
                  f"On {jev['runs']} paired runs of {jev['fixtures']} fixtures" + (f"; **{jev['unlabelled']} findings still unlabelled**" if jev["unlabelled"] else "") + ".", "",
                  "| cost | | gain | |", "|---|---|---|---|",
                  f"| Jev input tokens / review | {fmt(jev['jev_tokens_per_review'], 'int')} | expected findings C found, B missed | {jev['gained']} |",
                  f"| extra provider cost / review | {fmt(jev['extra_cost_per_review'], 'usd')} | expected findings B found, C missed | {jev['lost']} |",
                  f"| extra latency / review | {fmt(jev['extra_seconds'], 'num')} s | wrong findings B → C | {jev['fp_b']} → {jev['fp_c']} ({jev['fp_removed']:+d} removed) |",
                  f"| Jev fallback rate | {fmt(jev['fallback_rate'])} | | |",
                  f"| LLM input tokens / review, B → C | {fmt(jev['llm_in_b'], 'int')} → {fmt(jev['llm_in_c'], 'int')} | **verdict** | {verdict} |",
                  "", f"Prices (USD per million tokens): LLM input {PRICES['llm_in']}, output {PRICES['llm_out']}, Jev input {PRICES['jev_in']}."]
    return "\n".join(lines) + "\n"


def split_by_kind(variant: str, records: dict, labels: dict) -> dict:
    """Precision on buggy fixtures and wrong findings per clean run, kept apart: rounds with targeted repeats run clean
    fixtures more often than buggy ones, so pooled precision would compare different mixes."""
    tp = fp = clean_fp = clean_runs = 0
    for fixture, _, record in runs_of(variant, records):
        report = record["report"]
        found = [(labels.get(finding_key(fixture, variant, f)) or {}).get("label", "").upper()
                 for f in report["findings"] if f["status"] in REPORTED]
        if report["expected"]["kind"] == "clean":
            clean_runs += 1
            clean_fp += found.count("FP")
        else:
            tp += found.count("TP")
            fp += found.count("FP")
    return {"buggy_precision": ratio(tp, tp + fp), "buggy_tp": tp, "buggy_fp": fp,
            "fp_per_clean_run": clean_fp / clean_runs if clean_runs else None, "clean_fp": clean_fp, "clean_runs": clean_runs}


def compare_rounds(dataset: str, base: str, new: str) -> str:
    """One variant of one round against one variant of another (e.g. full:C = review-v3 with Jev against v4:C =
    review-v4 with Jev). Each side is scored with its own round's labels; fixtures are paired by name."""
    sides = []
    for spec in (base, new):
        round_name, _, variant = spec.partition(":")
        records = {k: r for k, r in load_results(dataset, round_name).items() if k[1] == variant}
        if not records:
            sys.exit(f"no cached {variant} runs for round {round_name}, {dataset} set")
        check_same_setup(records, False)
        labels = read_adjudication(adjudication_path(round_name, dataset))
        sides.append({"spec": spec, "variant": variant, "records": records, "labels": labels,
                      "prompt": next(iter(records.values()))["report"]["promptVersion"],
                      "metrics": variant_metrics(variant, records, labels),
                      "severity": severity_metrics(variant, records, labels),
                      "split": split_by_kind(variant, records, labels),
                      "rates": hit_rates(variant, records, labels),
                      "stages": stage_metrics(variant, records, labels)})
    b, n = sides
    pending = b["metrics"]["unlabelled"] + n["metrics"]["unlabelled"]
    common = sorted(set(b["rates"]) & set(n["rates"]))
    wins = [fx for fx in common if n["rates"][fx] > b["rates"][fx]]
    losses = [fx for fx in common if n["rates"][fx] < b["rates"][fx]]
    p = sign_test(len(wins), len(losses))
    head = [f"{s['spec']} (`{s['prompt']}`)" for s in sides]
    lines = [f"# Round comparison — {dataset} set, {dt.date.today().isoformat()}", "",
             f"Base {head[0]} against new {head[1]}. Each side is scored with its own round's labels."
             + (f" **{pending} findings still unlabelled: label-based numbers are pending.**" if pending else ""), "",
             f"| metric | {head[0]} | {head[1]} |", "|---|---|---|"]

    def both(name, cell):
        lines.append(f"| {name} | {cell(b)} | {cell(n)} |")

    both("runs", lambda s: str(s["metrics"]["runs"]))
    both("finding recall", lambda s: f"{fmt(s['metrics']['recall'])} ({s['metrics']['expected_hit']}/{s['metrics']['expected_total']})")
    both("precision on buggy fixtures", lambda s: f"{fmt(s['split']['buggy_precision'])} ({s['split']['buggy_tp']}/{s['split']['buggy_tp'] + s['split']['buggy_fp']})")
    both("wrong findings per clean run", lambda s: f"{fmt(s['split']['fp_per_clean_run'], 'num2')} ({s['split']['clean_fp']} in {s['split']['clean_runs']} runs)")
    both("clean runs with any wrong finding", lambda s: f"{fmt(s['metrics']['clean_fp_rate'])} of {s['metrics']['clean']}")
    both("pooled precision (mix differs between rounds)", lambda s: f"{fmt(s['metrics']['precision'])} ({s['metrics']['tp']}/{s['metrics']['tp'] + s['metrics']['fp']})")
    both("HIGH expected bugs only in the summary", lambda s: f"{s['severity']['high_summary_only']} of {s['severity']['high_found']}")
    both("final severity = answer key", lambda s: f"{fmt(s['severity']['agree'])} of {s['severity']['judged']}")
    both("floor raised severity: correct / wrong findings", lambda s: f"{s['severity']['floor_tp']} / {s['severity']['floor_fp']}")
    if b["stages"] and n["stages"]:
        both("expected rule: not a candidate / dropped by ranker / kept",
             lambda s: f"{s['stages']['not_candidate']} / {s['stages']['dropped']} / {s['stages']['kept']}")
        both("bug found without its rule in the prompt", lambda s: str(s["stages"]["found_without_rule"]))
    both("findings reported / run", lambda s: fmt(s["metrics"]["reported"] / s["metrics"]["runs"], "num"))
    both("LLM output tokens / review", lambda s: fmt(s["metrics"]["llm_out"], "int"))
    both("provider cost / review (USD)", lambda s: fmt(s["metrics"]["cost"], "usd"))
    both("latency / review (s)", lambda s: fmt(s["metrics"]["seconds"], "num"))
    lines += ["", f"Per buggy fixture (share of runs that caught the expected finding), {len(common)} fixtures: new better on "
              f"{len(wins)} ({', '.join(wins) or '–'}), worse on {len(losses)} ({', '.join(losses) or '–'}), "
              f"tie on {len(common) - len(wins) - len(losses)}; sign test p = {'–' if p is None else f'{p:.2f}'}."]
    return "\n".join(lines) + "\n"


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8")  # the Windows console defaults to cp1252 (pitfalls §8)
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("command", nargs="?", default="score", choices=["score", "prepare", "compare"])
    ap.add_argument("--set", default="dev")
    ap.add_argument("--round", default="full", help="evaluation round (lite = the first one-run evaluation)")
    ap.add_argument("--base", default="full:C", help="compare: ROUND:VARIANT of the baseline")
    ap.add_argument("--new", default="v4:C", help="compare: ROUND:VARIANT to compare with it")
    ap.add_argument("--allow-mixed", action="store_true", help="score runs made with different models or prompts")
    ap.add_argument("--price-llm-in", type=float, default=PRICES["llm_in"])
    ap.add_argument("--price-llm-out", type=float, default=PRICES["llm_out"])
    ap.add_argument("--price-jev", type=float, default=PRICES["jev_in"])
    args = ap.parse_args()
    PRICES.update(llm_in=args.price_llm_in, llm_out=args.price_llm_out, jev_in=args.price_jev)

    if args.command == "compare":
        text = compare_rounds(args.set, args.base, args.new)
        out = round_dir(args.new.partition(":")[0]) / f"compare-{args.set}-{dt.date.today().isoformat()}.md"
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(text, encoding="utf-8")
        print(text)
        print(f"written to {out}")
        return 0

    records = load_results(args.set, args.round)
    if not records:
        sys.exit(f"no cached results for round {args.round}, {args.set} set: run evaluation/run_eval.py first")
    check_same_setup(records, args.allow_mixed)
    adjudication = adjudication_path(args.round, args.set)
    if args.command == "prepare":
        total, labelled = prepare(records, adjudication)
        print(f"{adjudication.name}: {total} findings to judge, {labelled} already labelled")
        return 0

    labels = read_adjudication(adjudication)
    variants = [v for v in VARIANT_ORDER if any(var == v for _, var, _ in records)]
    metrics = [variant_metrics(v, records, labels) for v in variants]
    text = markdown(args.set, records, metrics, jev_cost_vs_gain(records, labels), labels, args.round)
    out = round_dir(args.round) / f"score-{args.set}-{dt.date.today().isoformat()}.md"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(text, encoding="utf-8")
    print(text)
    print(f"written to {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
