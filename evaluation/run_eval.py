"""Run fixtures x variants through the dry-run API and keep every response (Chunk 10, ADR-0011).

Usage:
    python evaluation/run_eval.py                      # round "full", dev set, A B C; clean fixtures 3 runs, buggy 1
    python evaluation/run_eval.py --round v4 --variants C   # prompt review-v4 with Jev (ADR-0023)
    python evaluation/run_eval.py --repeat-policy all  # every fixture 3 runs: after a model or prompt change
    python evaluation/run_eval.py --repeat-fixtures purchase-limit-boxed   # also repeat these buggy ones
    python evaluation/run_eval.py --variants A,B       # e.g. without Jev access
    python evaluation/run_eval.py --fixtures list-orders-unpaginated --fresh
    python evaluation/run_eval.py --set heldout --repeats 3   # once, at the very end (PLAN §8)
    python evaluation/run_eval.py --round lite         # the first one-run evaluation (results/cache/<set>/)

The app must be running (http://localhost:8080) with a real LLM key; for variant C also TYPESAFE_API_KEY.
Java owns the reviewer: this script only POSTs /api/dry-run/fixture/{id} with {"config": {"retrievalMode": ...}}
and saves what comes back. Nothing is posted to GitHub.

Rounds and repeats: a round is one frozen setup (guidelines, fixtures); its results live in results/<round>/ (the
first round, "lite", keeps its original place, results/cache/). Runs go repeat by repeat, so an interrupted run still
has complete early repeats.

Which fixtures are repeated (--repeat-policy). In the full round, 3 repeats never changed which expected bugs were
caught (90 of 90 fixture/variant groups); only the false-positive count on clean fixtures varied (6 of 90). So the
default, "targeted", runs every CLEAN fixture --repeats times and every buggy fixture once, plus the buggy fixtures
named in --repeat-fixtures (score.py lists those whose variants disagreed). Every variant gets the same runs, so the
comparison stays paired per fixture. "all" repeats every fixture: use it when the model or the prompt changes.

Caching: a response is stored at results/<round>/cache/<set>/<fixture>__<variant>__r<N>.json and reused on the next
run, so a crash or a 429 storm never pays twice. The cache key is (case, variant, repeat); the response itself
records the prompt version and model, and score.py refuses to mix runs with different ones. --fresh ignores the cache.
Every call made in this run is also appended to results/<round>/<date>-<variant>.jsonl.

Throttled (one call every --throttle seconds) and retries 429 / 502 / 503 with exponential backoff, because free
LLM tiers rate-limit (pitfalls §8). Standard library only.
"""
import argparse
import datetime as dt
import json
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).parent
VARIANTS = {"A": "NONE", "B": "SIMILARITY", "C": "JEV"}
RETRYABLE = {429, 502, 503}


def fixture_ids(dataset: str) -> list[str]:
    folder = ROOT / "datasets" / dataset
    return sorted(p.name for p in folder.iterdir() if (p / "fixture.json").exists())


def fixture_kind(dataset: str, fixture: str) -> str:
    return json.loads((ROOT / "datasets" / dataset / fixture / "fixture.json").read_text(encoding="utf-8"))["kind"]


def runs_for(fixture: str, kind: str, policy: str, repeats: int, repeat_fixtures: set[str]) -> int:
    """How many runs a fixture gets (the same for every variant, so the comparison stays paired)."""
    if policy == "all" or kind == "clean" or fixture in repeat_fixtures:
        return repeats
    return 1


LEGACY_ROUND = "lite"


def round_dir(round_name: str) -> Path:
    return ROOT / "results" if round_name == LEGACY_ROUND else ROOT / "results" / round_name


def cache_path(round_name: str, dataset: str, fixture: str, variant: str, repeat: int) -> Path:
    if round_name == LEGACY_ROUND:
        return ROOT / "results" / "cache" / dataset / f"{fixture}__{variant}.json"
    return round_dir(round_name) / "cache" / dataset / f"{fixture}__{variant}__r{repeat}.json"


def call(base_url: str, fixture: str, mode: str, timeout: float) -> tuple[dict, float]:
    body = json.dumps({"config": {"retrievalMode": mode}}).encode()
    req = urllib.request.Request(f"{base_url}/api/dry-run/fixture/{fixture}", data=body,
                                 headers={"Content-Type": "application/json"}, method="POST")
    started = time.monotonic()
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read()), time.monotonic() - started


def call_with_retries(base_url: str, fixture: str, mode: str, timeout: float, retries: int, backoff: float) -> tuple[dict, float]:
    for attempt in range(retries + 1):
        try:
            return call(base_url, fixture, mode, timeout)
        except urllib.error.HTTPError as e:
            detail = e.read().decode(errors="replace")[:300]
            if e.code not in RETRYABLE or attempt == retries:
                raise RuntimeError(f"HTTP {e.code}: {detail}") from e
            wait = backoff * 2.0 ** attempt  # 2.0, not 2: int ** int is typed Any (negative powers give a float)
            print(f'    HTTP {e.code}, retrying in {wait:.0f}s ({attempt + 1}/{retries})', flush=True)
            time.sleep(wait)
    raise AssertionError("unreachable")


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8")  # the Windows console defaults to cp1252 (pitfalls §8)
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--set", default="dev", help="dataset folder under evaluation/datasets (dev | heldout)")
    ap.add_argument("--variants", default="A,B,C", help="comma-separated subset of A,B,C")
    ap.add_argument("--fixtures", default="", help="comma-separated fixture ids (default: all in the set)")
    ap.add_argument("--round", default="full", help="results folder of one frozen setup (lite = the first evaluation)")
    ap.add_argument("--repeats", type=int, default=3, help="runs for a repeated fixture")
    ap.add_argument("--repeat-policy", choices=["targeted", "all"], default="targeted",
                    help="targeted: clean fixtures and --repeat-fixtures get --repeats runs, other buggy ones 1; all: every fixture")
    ap.add_argument("--repeat-fixtures", default="", help="comma-separated buggy fixtures to repeat as well")
    ap.add_argument("--fresh", action="store_true", help="ignore cached responses")
    ap.add_argument("--base-url", default="http://localhost:8080")
    ap.add_argument("--throttle", type=float, default=6.0, help="seconds between calls")
    ap.add_argument("--retries", type=int, default=4)
    ap.add_argument("--backoff", type=float, default=15.0, help="first retry delay in seconds, doubled each retry")
    ap.add_argument("--timeout", type=float, default=240.0)
    args = ap.parse_args()

    variants = [v.strip().upper() for v in args.variants.split(",") if v.strip()]
    unknown = [v for v in variants if v not in VARIANTS]
    if unknown:
        ap.error(f"unknown variant(s) {unknown}; use A, B, C")
    fixtures = [f for f in args.fixtures.split(",") if f] or fixture_ids(args.set)
    repeat_fixtures = {f for f in args.repeat_fixtures.split(",") if f}
    runs = {f: 1 if args.round == LEGACY_ROUND else  # the lite round has one run per variant
            runs_for(f, fixture_kind(args.set, f), args.repeat_policy, args.repeats, repeat_fixtures) for f in fixtures}
    print(f"{sum(runs.values()) * len(variants)} calls planned ({len(fixtures)} fixtures x {len(variants)} variant(s))", flush=True)
    today = dt.date.today().isoformat()
    out_dir = round_dir(args.round)
    out_dir.mkdir(parents=True, exist_ok=True)

    failures = 0
    called = False
    for repeat in range(1, max(runs.values()) + 1):
        for fixture in (f for f in fixtures if runs[f] >= repeat):
            for variant in variants:
                tag = f"{fixture:<36} {variant} r{repeat}"
                path = cache_path(args.round, args.set, fixture, variant, repeat)
                if path.exists() and not args.fresh:
                    print(f"{tag}  cached", flush=True)
                    continue
                if called:
                    time.sleep(args.throttle)
                called = True
                try:
                    report, seconds = call_with_retries(args.base_url, fixture, VARIANTS[variant], args.timeout, args.retries, args.backoff)
                except (RuntimeError, urllib.error.URLError, TimeoutError) as e:
                    failures += 1
                    print(f"{tag}  FAILED: {e}", flush=True)
                    continue
                record = {"round": args.round, "set": args.set, "fixture": fixture, "variant": variant, "repeat": repeat,
                          "mode": VARIANTS[variant], "wallSeconds": round(seconds, 2),
                          "ranAt": dt.datetime.now().isoformat(timespec="seconds"), "report": report}
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(json.dumps(record, indent=1), encoding="utf-8")
                with (out_dir / f"{today}-{variant}.jsonl").open("a", encoding="utf-8") as out:
                    out.write(json.dumps(record) + "\n")
                ranking = report.get("ranking") or {}
                print(f"{tag}  {len(report['findings'])} findings, {report['inputTokens']} in / "
                      f"{report['outputTokens']} out, {seconds:.1f}s {ranking.get('outcome', '')}", flush=True)
    print(f"done: {failures} failed call(s)")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
