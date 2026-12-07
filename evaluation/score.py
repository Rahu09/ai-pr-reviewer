"""Score the cached dry-run results against the owner's labels (Chunk 10, PLAN §8, ADR-0011).

Usage:
    python evaluation/score.py prepare     # create / update evaluation/adjudication.csv (existing labels are kept)
    python evaluation/score.py             # metrics table -> stdout and results/score-<date>.md
    python evaluation/score.py --set held out

Ground truth is the owner's manual labels in adjudication.csv, never another model's verdict. One row per finding
that would reach the PR (PUBLISHABLE or SUMMARY_ONLY); SUPPRESSED findings never reach anyone and are only counted.
Columns the owner fills in:
    label        TP = correct and worth a reviewer's time; FP = wrong, not useful, or a duplicate of another row
                 of the same run
    matches      for a TP that IS one of the fixture's expected findings: that finding's rule id (e.g. API-03);
                 blank for a correct finding the answer key doesn't list (it counts for precision, not recall)
    citation_ok  only when cited_rules is not empty: Y if the cited guideline really supports the comment, else N
    note         why, in a few words (required when you overrule auto_hint)
auto_hint is a heuristic to speed labeling up (same file, line within ±3 of an expected finding). It is NOT a label.
A row whose note starts with "[draft]" is a proposal (e.g. drafted by the assistant): it counts as UNLABELLED until the
owner checks it and removes the "[draft]" tag. Only confirmed rows are ground truth (ADR-0011).

Metrics are computed from labeled rows only; anything unlabelled is reported, never guessed. Retrieval, token and
latency numbers need no labels. Standard library only.
"""
import argparse
import csv
import datetime as dt
import hashlib
import json
import sys
from pathlib import Path

ROOT = Path(__file__).parent
ADJUDICATION = ROOT / "adjudication.csv"
COLUMNS = ["key", "fixture", "kind", "variant", "status", "file", "line", "category", "title", "cited_rules",
           "auto_hint", "label", "matches", "citation_ok", "note"]
OWNER_COLUMNS = ["label", "matches", "citation_ok", "note"]
REPORTED = {"PUBLISHABLE", "SUMMARY_ONLY"}
VARIANT_ORDER = ["A", "B", "C"]
LINE_TOLERANCE = 3


# ---------- loading ----------

def load_results(dataset: str) -> dict[tuple[str, str], dict]:
    """(fixture, variant) -> cached run record written by run_eval.py."""
    folder = ROOT / "results" / "cache" / dataset
    records = {}
    for path in sorted(folder.glob("*__*.json")) if folder.exists() else []:
        record = json.loads(path.read_text(encoding="utf-8"))
        records[(record["fixture"], record["variant"])] = record
    return records


def check_same_setup(records: dict, allow_mixed: bool) -> None:
    """PLAN §8: variants differ in retrieval only. Refuse to score runs made with different models or prompts."""
    setups = {(r["report"]["provider"], r["report"]["model"], r["report"]["promptVersion"]) for r in records.values()}
    if len(setups) > 1 and not allow_mixed:
        sys.exit(f"results mix several model/prompt setups {sorted(setups)}; rerun with --fresh or pass --allow-mixed")


# ---------- adjudication rows ----------

def finding_key(fixture: str, variant: str, f: dict) -> str:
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
    rows = []
    for (fixture, variant), record in sorted(records.items()):
        report = record["report"]
        expected = report["expected"]["expectedFindings"] if report.get("expected") else []
        for f in report["findings"]:
            if f["status"] not in REPORTED:
                continue
            rows.append({
                "key": finding_key(fixture, variant, f), "fixture": fixture, "kind": report["expected"]["kind"],
                "variant": variant, "status": f["status"], "file": (f.get("path") or "").rsplit("/", 1)[-1],
                "line": f.get("line") or "", "category": f.get("category") or "", "title": f.get("title") or "",
                "cited_rules": cited_rules(report, f.get("evidenceRefs")), "auto_hint": auto_hint(f, expected),
                "label": "", "matches": "", "citation_ok": "", "note": ""})
    return rows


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


def variant_metrics(variant: str, records: dict, labels: dict) -> dict:
    runs = {fx: r["report"] for (fx, v), r in records.items() if v == variant}
    tp = fp = unlabelled = suppressed = cites_ok = cites_bad = 0
    clean_with_fp = clean = 0
    expected_total = expected_hit = 0
    recall3 = recall8 = with_rules = 0
    for fixture, report in runs.items():
        meta = report["expected"]
        run_fp = 0
        for f in report["findings"]:
            if f["status"] not in REPORTED:
                suppressed += 1
                continue
            row = labels.get(finding_key(fixture, variant, f))
            label = (row or {}).get("label", "").upper()
            if label == "TP":
                tp += 1
            elif label == "FP":
                fp += 1
                run_fp += 1
            else:
                unlabelled += 1
            ok = (row or {}).get("citation_ok", "").upper()
            cites_ok += ok == "Y"
            cites_bad += ok == "N"
        if meta["kind"] == "clean":
            clean += 1
            clean_with_fp += run_fp > 0
        expected_total += len(meta["expectedFindings"])
        expected_hit += len(matched_expected(fixture, variant, report, labels))
        rules = set(meta.get("expectedRuleIds") or [])
        retrieval = report.get("retrieval") or {}
        if rules and retrieval.get("mode") != "NONE":
            with_rules += 1
            recall3 += bool(rules & {h["ruleId"] for h in retrieval.get("selected", [])})
            recall8 += bool(rules & {h["ruleId"] for h in retrieval.get("candidates", [])})
    reviewed = sum(len(r["filesReviewed"]) for r in runs.values())
    skipped = sum(len(r["filesSkipped"]) for r in runs.values())
    walls = [r["wallSeconds"] for (_, v), r in records.items() if v == variant]
    fallbacks = sum(1 for r in runs.values() if (r.get("ranking") or {}).get("outcome") == "FELL_BACK")
    return {
        "variant": variant, "runs": len(runs), "reported": tp + fp + unlabelled, "unlabelled": unlabelled,
        "suppressed": suppressed, "tp": tp, "fp": fp,
        "precision": ratio(tp, tp + fp),
        "recall": ratio(expected_hit, expected_total), "expected_hit": expected_hit, "expected_total": expected_total,
        "clean_fp_rate": ratio(clean_with_fp, clean), "clean": clean,
        "citation_ok": ratio(cites_ok, cites_ok + cites_bad), "citations": cites_ok + cites_bad,
        "recall_at_3": ratio(recall3, with_rules), "recall_at_8": ratio(recall8, with_rules),
        "llm_in": mean([r["inputTokens"] for r in runs.values()]), "llm_out": mean([r["outputTokens"] for r in runs.values()]),
        "jev_in": mean([jev_tokens(r) for r in runs.values()]) if variant == "C" else None,
        "seconds": mean(walls), "skipped_pct": ratio(skipped, reviewed + skipped),
        "fallbacks": fallbacks,
    }


def jev_cost_vs_gain(records: dict, labels: dict) -> dict | None:
    """PLAN §8: what C (Jev) costs and what it buys, relative to B, on the fixtures both variants ran."""
    common = sorted({fx for fx, v in records if v == "B"} & {fx for fx, v in records if v == "C"})
    if not common:
        return None
    b = {fx: records[(fx, "B")] for fx in common}
    c = {fx: records[(fx, "C")] for fx in common}
    gained = lost = fp_b = fp_c = unlabelled = 0
    for fx in common:
        hit_b = matched_expected(fx, "B", b[fx]["report"], labels)
        hit_c = matched_expected(fx, "C", c[fx]["report"], labels)
        gained += len(hit_c - hit_b)
        lost += len(hit_b - hit_c)
        for variant, rec in (("B", b[fx]), ("C", c[fx])):
            for f in rec["report"]["findings"]:
                if f["status"] in REPORTED:
                    label = labels.get(finding_key(fx, variant, f), {}).get("label", "").upper()
                    unlabelled += label not in ("TP", "FP")
                    if label == "FP":
                        fp_b += variant == "B"
                        fp_c += variant == "C"
    jev_total = sum(jev_tokens(r["report"]) for r in c.values())
    net = gained - lost
    return {
        "fixtures": len(common), "unlabelled": unlabelled,
        "jev_tokens_per_review": jev_total / len(common),
        "extra_seconds": mean([c[fx]["wallSeconds"] - b[fx]["wallSeconds"] for fx in common]),
        "fallback_rate": sum((r["report"].get("ranking") or {}).get("outcome") == "FELL_BACK" for r in c.values()) / len(common),
        "llm_in_b": mean([r["report"]["inputTokens"] for r in b.values()]),
        "llm_in_c": mean([r["report"]["inputTokens"] for r in c.values()]),
        "gained": gained, "lost": lost, "net": net, "fp_b": fp_b, "fp_c": fp_c, "fp_removed": fp_b - fp_c,
        "jev_tokens_per_extra_tp": jev_total / net if net > 0 else None,
    }


# ---------- output ----------

def fmt(value, kind: str = "pct") -> str:
    if value is None:
        return "–"
    if kind == "pct":
        return f"{value:.0%}"
    if kind == "int":
        return f"{value:,.0f}"
    return f"{value:.1f}"


def markdown(dataset: str, records: dict, metrics: list[dict], jev: dict | None) -> str:
    first = next(iter(records.values()))["report"]
    lines = [f"# Evaluation results — {dataset} set, {dt.date.today().isoformat()}", "",
             f"Model `{first['provider']}/{first['model']}`, prompt `{first['promptVersion']}`, one run per variant. "
             "Precision, recall, clean FP rate and citation correctness use the owner's labels only.", "",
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

    row("runs", "runs", "int")
    row("findings reported (unlabelled)", "reported", "int", lambda m: f"{m['unlabelled']}")
    row("finding precision", "precision", extra=lambda m: f"{m['tp']}/{m['tp'] + m['fp']}", needs_labels=True)
    row("finding recall", "recall", extra=lambda m: f"{m['expected_hit']}/{m['expected_total']}", needs_labels=True)
    row("clean-case FP rate", "clean_fp_rate", extra=lambda m: f"of {m['clean']} clean", needs_labels=True)
    row("citation correctness", "citation_ok", extra=lambda m: f"{m['citations']} cited", needs_labels=True)
    row("retrieval recall@3 (rule in prompt)", "recall_at_3")
    row("retrieval recall@8 (rule in candidates)", "recall_at_8")
    row("suppressed by the validator", "suppressed", "int")
    row("LLM input tokens / review", "llm_in", "int")
    row("LLM output tokens / review", "llm_out", "int")
    row("Jev input tokens / review", "jev_in", "int")
    row("latency / review (s, wall)", "seconds", "num")
    row("files skipped", "skipped_pct")
    row("Jev fallbacks", "fallbacks", "int")

    if jev:
        if jev["unlabelled"]:
            verdict = "pending: label adjudication.csv first"
        elif jev["jev_tokens_per_extra_tp"] is not None:
            verdict = f"{fmt(jev['jev_tokens_per_extra_tp'], 'int')} Jev tokens per extra correct finding"
        else:
            verdict = "no net gain in correct findings: Jev only adds cost here"
        lines += ["", "## Jev cost vs gain (C vs B, PLAN §8)", "",
                  f"On the {jev['fixtures']} fixtures both variants ran" + (f"; **{jev['unlabelled']} findings still unlabelled**" if jev["unlabelled"] else "") + ".", "",
                  "| cost | | gain | |", "|---|---|---|---|",
                  f"| Jev input tokens / review | {fmt(jev['jev_tokens_per_review'], 'int')} | expected findings C found, B missed | {jev['gained']} |",
                  f"| extra latency / review | {fmt(jev['extra_seconds'], 'num')} s | expected findings B found, C missed | {jev['lost']} |",
                  f"| Jev fallback rate | {fmt(jev['fallback_rate'])} | wrong findings B → C | {jev['fp_b']} → {jev['fp_c']} ({jev['fp_removed']:+d} removed) |",
                  f"| LLM input tokens / review, B → C | {fmt(jev['llm_in_b'], 'int')} → {fmt(jev['llm_in_c'], 'int')} | **verdict** | {verdict} |"]
    return "\n".join(lines) + "\n"


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8")  # the Windows console defaults to cp1252 (pitfalls §8)
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("command", nargs="?", default="score", choices=["score", "prepare"])
    ap.add_argument("--set", default="dev")
    ap.add_argument("--allow-mixed", action="store_true", help="score runs made with different models or prompts")
    args = ap.parse_args()

    records = load_results(args.set)
    if not records:
        sys.exit(f"no cached results for the {args.set} set: run evaluation/run_eval.py first")
    check_same_setup(records, args.allow_mixed)
    if args.command == "prepare":
        total, labelled = prepare(records)
        print(f"{ADJUDICATION.name}: {total} findings to judge, {labelled} already labelled")
        return 0

    labels = read_adjudication()
    variants = [v for v in VARIANT_ORDER if any(var == v for _, var in records)]
    metrics = [variant_metrics(v, records, labels) for v in variants]
    text = markdown(args.set, records, metrics, jev_cost_vs_gain(records, labels))
    out = ROOT / "results" / f"score-{args.set}-{dt.date.today().isoformat()}.md"
    out.parent.mkdir(exist_ok=True)
    out.write_text(text, encoding="utf-8")
    print(text)
    print(f"written to {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
