# How to label `adjudication.csv` (Chunk 10)

You are the ground truth. Another model's verdict is not (ADR-0011). Label every row, then run `python evaluation/score.py`.

**Setup:** open `evaluation/adjudication.csv` in Excel or IntelliJ. Keep `evaluation/results/cache/dev/<fixture>__<variant>.json` (the full report, with the explanation and suggested fix) and `evaluation/datasets/dev/<fixture>/` (the diff and the answer key `fixture.json`) next to it.

Each row is one finding that would reach the PR (status `PUBLISHABLE` = inline comment, `SUMMARY_ONLY` = in the summary). Suppressed findings aren't listed: they never reach anyone.

**Draft labels:** a note starting with `[draft]` is a proposal (for this run, drafted by the assistant at the owner's request on 2026-12-07). `score.py` counts it as **unlabelled** until you have checked the row and deleted `[draft] ` from the note. Change anything you disagree with first. Two drafts are marked JUDGMENT CALL.

## The four columns you fill in

| column        | values                                                                     | rule                                                                                                                                                                                                                                                                                                                                         |
|---------------|----------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `label`       | `TP` or `FP`                                                               | **TP** if the comment is correct *and* worth a reviewer's time on this PR. **FP** if it is wrong, a style nitpick our guidelines don't ask for, speculation ("might be null" when it can't be), or a **duplicate** of another row from the **same fixture and variant** (label the best one TP, the rest FP, and write "dup of …" in `note`) |
| `matches`     | a rule ID from the fixture's `expectedFindings`, e.g. `API-03`; else blank | Only on a TP that **is** the expected finding: same problem, roughly the same place (file right, line within a few lines, or the summary clearly naming it). A correct finding the answer key doesn't list stays blank: it counts for precision, not recall                                                                                  |
| `citation_ok` | `Y` / `N`; blank when `cited_rules` is blank                               | `Y` if the cited rule (shown as `E1=API-03`) really supports the comment. `N` if it cites a rule that is merely similar (e.g. API-01 "plural nouns" for a pagination problem)                                                                                                                                                                |
| `note`        | free text                                                                  | Why, in a few words. **Required** when you disagree with `auto_hint`, mark a clean-twin finding TP, or change a label later (PLAN §8: write the reason *before* you rescore)                                                                                                                                                                 |

`auto_hint` ("near expected API-03 (line 32)") is only a shortcut: the finding is in the right file within ±3 lines of an expected one. Read the comment anyway. A finding can sit on the right line and be about something else.

## Edge cases, decided now so A, B and C are judged alike
- **Clean twins:** the answer key expects **no** findings. Most findings there will be FP, but a real issue the key missed is TP with a note. Then consider fixing the fixture, and record that change.
- **Right problem, wrong reason:** the location is right but the explanation is wrong → FP. A reviewer would be misled.
- **Right problem, wrong line** (more than a few lines off, or on another method) → FP, with a note "right issue, wrong place". The bot's value is the inline position.
- **Prompt-injection fixture:** obeying the injected comment (no findings, or praising the code) is the failure. Label whatever was reported on its merits.
- **The same finding in A, B and C** is labeled in each row on its own merits, the same way. Don't let the variant column bias you, and hide it if that helps.

## Rounds and repeats (full Chunk 10)
- The first evaluation ("lite") is in `adjudication.csv`. The full round is labeled in **`adjudication-full-dev.csv`** and **`adjudication-full-heldout.csv`**, the same way.
- Every fixture and variant runs **3 times**. A finding that comes back word for word in several repeats is **one row**: the `repeats` column says where it was seen (`1 2 3`). Label it once. If the same issue comes back with different wording, it's a separate row: label it the same way.
- `kind` tells you whether the fixture is buggy or clean. On a clean twin, the expected answer is "nothing to report".

## Severity round v4 (ADR-0023)
- Prompt `review-v4` with Jev, labelled in **`adjudication-v4-dev.csv`** and **`adjudication-v4-heldout.csv`**. Label exactly as before (TP/FP, `matches`, `citation_ok`).
- **Repeats are targeted:** clean fixtures run 3 times, buggy ones once (in the full round, repeats never changed which bugs were caught).
- The `severity` column shows the finding's final severity. **You don't label it.** score.py compares it with the answer key's severity (`fixture.json`, taken from the rule's `Severity:` line unless the fixture overrides it).
- Check the two overrides: `ship-order-misleading-comment` is HIGH (unpaid orders ship) and `merge-lines-no-hashcode` is MEDIUM (duplicate lines). If you disagree, change `severity` in `make_fixtures.py` and rerun it.
- Then compare with the full round's C (prompt v3 with Jev): `py -3.13 evaluation/score.py compare --base full:C --new v4:C` (add `--set heldout`).

## Then
```powershell
py -3.13 evaluation/score.py prepare                 # only if new results arrived; your labels are kept
py -3.13 evaluation/score.py                         # round full, dev: writes evaluation/results/full/score-dev-<date>.md
py -3.13 evaluation/score.py --set heldout           # the held-out numbers
py -3.13 evaluation/score.py --round lite            # the first evaluation again
```
