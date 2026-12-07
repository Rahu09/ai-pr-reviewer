"""Run fixtures x variants through the dry-run API and keep every response (Chunk 10, ADR-0011).

Usage:
    python evaluation/run_eval.py                      # dev set, variants A B C
    python evaluation/run_eval.py --variants A,B       # e.g. without Jev access
    python evaluation/run_eval.py --fixtures list-orders-unpaginated --fresh
    python evaluation/run_eval.py --set heldout        # once, at the very end (PLAN §8)

The app must be running (http://localhost:8080) with a real LLM key; for variant C also TYPESAFE_API_KEY.
Java owns the reviewer: this script only POSTs /api/dry-run/fixture/{id} with {"config": {"retrievalMode": ...}}
and saves what comes back. Nothing is posted to GitHub.

Caching: a response is stored at results/cache/<set>/<fixture>__<variant>.json and reused on the next run, so a
crash or a 429 storm never pays twice. The cache key is (case, variant); the response itself records the prompt
version and model, and score.py refuses to mix runs with different ones. --fresh ignores the cache (repeats).
Every call made in this run is also appended to results/<date>-<variant>.jsonl.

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


def cache_path(dataset: str, fixture: str, variant: str) -> Path:
    return ROOT / "results" / "cache" / dataset / f"{fixture}__{variant}.json"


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
            wait = backoff * 2 ** attempt
            print(f"    HTTP {e.code}, retrying in {wait:.0f}s ({attempt + 1}/{retries})", flush=True)
            time.sleep(wait)
    raise AssertionError("unreachable")


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8")  # the Windows console defaults to cp1252 (pitfalls §8)
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--set", default="dev", help="dataset folder under evaluation/datasets (dev | heldout)")
    ap.add_argument("--variants", default="A,B,C", help="comma-separated subset of A,B,C")
    ap.add_argument("--fixtures", default="", help="comma-separated fixture ids (default: all in the set)")
    ap.add_argument("--fresh", action="store_true", help="ignore cached responses (a fresh repeat)")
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
    today = dt.date.today().isoformat()
    (ROOT / "results").mkdir(exist_ok=True)

    failures = 0
    called = False
    for fixture in fixtures:
        for variant in variants:
            path = cache_path(args.set, fixture, variant)
            if path.exists() and not args.fresh:
                print(f"{fixture:<32} {variant}  cached", flush=True)
                continue
            if called:
                time.sleep(args.throttle)
            called = True
            try:
                report, seconds = call_with_retries(args.base_url, fixture, VARIANTS[variant], args.timeout, args.retries, args.backoff)
            except (RuntimeError, urllib.error.URLError, TimeoutError) as e:
                failures += 1
                print(f"{fixture:<32} {variant}  FAILED: {e}", flush=True)
                continue
            record = {"set": args.set, "fixture": fixture, "variant": variant, "mode": VARIANTS[variant],
                      "wallSeconds": round(seconds, 2), "ranAt": dt.datetime.now().isoformat(timespec="seconds"), "report": report}
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(json.dumps(record, indent=1), encoding="utf-8")
            with (ROOT / "results" / f"{today}-{variant}.jsonl").open("a", encoding="utf-8") as out:
                out.write(json.dumps(record) + "\n")
            ranking = report.get("ranking") or {}
            print(f"{fixture:<32} {variant}  {len(report['findings'])} findings, {report['inputTokens']} in / "
                  f"{report['outputTokens']} out, {seconds:.1f}s {ranking.get('outcome', '')}", flush=True)
    print(f"done: {failures} failed call(s)")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
