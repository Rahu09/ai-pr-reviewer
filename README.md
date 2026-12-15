# AI PR Reviewer

A GitHub App in **Java 25 + Spring Boot 4** that reviews Java pull requests with an LLM, checks every finding in plain Java, and posts advisory inline comments as a bot.

> Personal portfolio project, built with AI assistance and used on one demo repository.
>
> **Status:** the reviewer works end to end on real pull requests. Deployment is built and was rehearsed on a test server; **live hosting is in progress**, so today the app runs on a laptop.

## The problem

Asking an LLM to review a diff is easy. Trusting the result isn't:
- it comments on the wrong line, or on code that isn't in the diff;
- it doesn't know the team's own rules;
- the code under review can contain instructions aimed at the model;
- webhooks arrive twice, APIs time out and processes crash, and nobody wants the same review posted twice.

This project puts ordinary, tested Java around the model to deal with each of these, and **measures** whether the result is any good.

## What it looks like

A real review on a [demo pull request](https://github.com/Rahu09/order-service-demo/pull/1), posted 15 seconds after GitHub sent the webhook:

![The bot's review of the demo PR: a summary, and an inline comment on line 32 of OrderController.java saying the collection endpoint is not paginated](images/bot-review.png)

The fix it suggests (`page` from 0, `size` 20 with a maximum of 100, a page object with `items`, `page`, `size` and `total`) is not generic advice. It comes from a [rule in that repository's guidelines](https://github.com/Rahu09/order-service-demo/blob/main/docs/api-conventions.md), which the app found and put in the prompt.

## How it works

```mermaid
flowchart TD
    GH["GitHub: PR opened or updated"] --> WH["Webhook<br/>verify HMAC, trusted PRs only"]
    WH -->|"one transaction"| Q[("Postgres<br/>delivery + review request")]
    Q -->|"claim with SKIP LOCKED"| W["ReviewWorker<br/>retries, crash recovery, daily cap"]
    W --> SNAP["Freeze the PR<br/>diff between exact commits"]
    SNAP --> ORC["ReviewOrchestrator"]
    DRY["Dry-run API<br/>local only, posts nothing"] --> ORC
    ORC --> LOC["Parse the diff<br/>every commentable line gets an ID: L1, L2..."]
    LOC --> RAG["Find guidelines<br/>pgvector top 8, Jev keeps at most 3"]
    RAG --> LLM["LLM via Spring AI<br/>Gemini or OpenAI, no tools"]
    LLM --> VAL["Validate in Java<br/>IDs back to real lines, drop the rest"]
    VAL --> DB[("Postgres<br/>run + all findings")]
    DB --> PUB["ReviewPublisher<br/>head unchanged? already posted? post once"]
    PUB -->|"one advisory review"| GH
```

1. **Webhook.** The signature is checked over the raw bytes. The delivery and a review request are stored in one transaction, then GitHub gets its answer.
2. **Queue.** A worker claims the request from a Postgres table and runs up to three reviews at once.
3. **Context.** The diff is fetched between the exact base and head commits. Every line that may be commented on gets an ID.
4. **Guidelines.** Vector search finds 8 candidate rules from the repo's own docs. Jev, a relevance-scoring model, keeps at most 3.
5. **Review.** The LLM returns structured findings that point at line IDs and rule IDs.
6. **Validation.** Java maps the IDs to real lines and drops what doesn't map. Dropped findings are stored with the reason.
7. **Publishing.** If the PR's head hasn't moved and this review isn't there yet, it's posted as one `COMMENT` review. It never approves or blocks.

It's one Spring Boot app and one database; the boxes are packages, not services. The dry-run API and the webhook use the **same** `ReviewOrchestrator`, so the evaluation measures the real reviewer.

## What it guarantees

| Guarantee | How |
|---|---|
| Every inline comment sits on a real line of the diff | The model never writes a line number. It picks an ID such as `L17`, and Java knows which file and line that is. It can still pick a neighbouring line |
| An accepted webhook isn't lost | Work is in Postgres before GitHub gets a `2xx`. After a crash, the request's lease expires and it runs again |
| A repeat doesn't post twice | Each review carries a hidden marker with the commit and settings. The app looks for it on GitHub before posting, so a lost response is safe too |
| A slow worker can't overwrite a newer one | Every claim has a fencing token, and database writes with an old token change nothing |
| Temporary failures are retried, permanent ones aren't | Timeouts, 429 and 5xx go back to the queue after 30 s, then 2 min. After 3 attempts the request is `FAILED`, with the error stored |
| The model can't act | It has no tools and returns only data. `@` mentions and forged markers in its text are neutralised |
| Strangers can't spend the budget | Only same-repo branches by allowlisted authors are reviewed, with a daily cap |

Processing is **at-least-once with a duplicate check**, not exactly-once. The remaining gap is listed under [Limitations](#limitations).

Crash recovery was also tried on the real process, not only in tests: it was killed in the middle of a review and restarted, and the PR ended up with exactly one review.

## Does it work? The evaluation

30 small pull requests, written for this test: 16 contain a classic Java bug, and the other 14 are fixed versions of them. Ten of the 30 were **held out**, meaning never used for tuning. Every variant reviewed every PR three times. An AI assistant drafted a right/wrong label for each finding, and I checked and confirmed every one.

| | A: LLM only | B: + vector search | C: + Jev ranking (default) |
|---|---|---|---|
| Bugs found, development set | 73% (24/33) | 64% (21/33) | **82% (27/33)** |
| Bugs found, held-out set | 40% (6/15) | 80% (12/15) | **100% (15/15)** |
| Findings that were right, development / held-out | 90% / 89% | 96% / 93% | 97% / 83% |
| Reviews of clean PRs with a false alarm, development / held-out | 11% / 7% | 4% / 7% | 4% / **20%** |
| Cost per review | $0.0026 | $0.0028 | $0.0034 |
| Time per review | 5.1 s | 5.4 s | 6.1 s |

**What I learned from it:**
- **C never found fewer bugs than A or B on any PR.** It wins where the team's rules matter, for example an HTTP client without timeouts.
- **Vector search alone isn't clearly better than no guidelines.** On one PR, a similar but wrong rule distracted the model from a bug it had found without any guidelines.
- **The price of C** is more false alarms on clean held-out code: 3 of 15 runs, against 1 of 15 for A and B.
- **Some ideas didn't work.** Adding keyword search improved the candidate rules from 6 to 9 of 11 but found no extra bugs, so it's switched off.
- **It still misses things.** No variant found the missing request validation or the `Integer ==` comparison, because the right rule never became a candidate.

**How far to trust it:** this is a small benchmark, not proof. The three repeats were almost identical, so the real sample is 16 buggy PRs, and no difference is statistically significant (C against A: p = 0.13). The bugs and seven of the rules were also written for this test, which makes finding the right rule easier than in real life. The default prompt has since moved from v3 to v4. A shorter follow-up round found the same bugs, with more false alarms on clean development PRs (5 in 27 runs instead of 1).

The test PRs, labels and scoring script are in [evaluation/](evaluation/).

## Limitations

- **One repository, Java files only**, and small PRs: up to 10 Java files and 400 changed lines. Skipped files are listed in the review with the reason.
- **Advisory.** "No issues found" doesn't mean the PR is safe to merge.
- **A double post is still possible** if two workers publish the same review within the same second.
- **A webhook sent while the app is down is lost.** GitHub doesn't resend it; pushing again or redelivering it from the App's settings does.
- **Every push gets a fresh review,** so an unfixed issue is reported again.
- **Not ready for a company yet.** That would need at least authentication on the internal API, secret scanning before code goes to the LLM, per-team budgets and monitoring.

## Run it locally

You need JDK 25, Docker and a Gemini or OpenAI API key.

**1. Configure.** Copy [.env.example](.env.example) to `.env` and set `POSTGRES_PASSWORD` (any value) and `GEMINI_API_KEY`. The other values are optional for a dry run. Without `TYPESAFE_API_KEY`, ranking falls back to vector similarity.

**2. Start it.** The first review downloads the local embedding model and its runtime (about 500 MB, once).

```bash
docker compose up -d            # Postgres with pgvector, on port 5433
cd backend
./mvnw spring-boot:run          # Windows PowerShell: .\mvnw.cmd spring-boot:run
```

**3. Review one of the test PRs.** This calls the LLM but posts nothing:

```bash
curl -s -X POST localhost:8080/api/dry-run/fixture/stock-reserve-race     # in PowerShell: curl.exe
```

The answer lists the findings next to `expected`, the bug that was planted. For the fixed version of the same change, use `stock-reserve-compute`.

<details>
<summary><b>Automatic reviews on your own repository</b></summary>

1. Create a GitHub App with *Pull requests: read and write*, *Contents: read* and the *Pull request* event. Install it on one repository.
2. Convert its private key and keep it outside this repo: `openssl pkcs8 -topk8 -nocrypt -in app.pem -out app-pkcs8.pem`.
3. In `.env`, set `GITHUB_APP_ID`, `GITHUB_APP_PRIVATE_KEY_PATH` (with forward slashes), `GITHUB_WEBHOOK_SECRET`, `REVIEWER_ALLOWED_REPOS` and `REVIEWER_ALLOWED_AUTHORS`.
4. Forward webhooks to your machine: `npx smee-client --url <your smee.io channel> --target http://localhost:8080/webhooks/github`.
5. Open a pull request.

Never expose `/api/**`: it has no login, calls a paid model and can post to GitHub. Only `/webhooks/github` and `/actuator/health` are meant to be public.

</details>

### Tests

```bash
cd backend
./mvnw verify
```

386 tests. They need Docker, because Testcontainers starts a real Postgres, but no API keys: GitHub, the LLM and Jev are replaced by stubs. They focus on what can really go wrong: line mapping, forged and repeated webhooks, concurrent claims, crashes after posting, lost responses and slow workers.

## Deployment

A version tag starts [a workflow](.github/workflows/deploy.yml) that runs the tests, builds an amd64 + arm64 image, and deploys it over SSH to one Linux server running Docker Compose: [Caddy](deploy/Caddyfile) for HTTPS, the app and Postgres. Running the workflow by hand with an older tag rolls back.

**State:** deploy, rollback, backup, restore and a reboot were rehearsed on a test server in Docker, with GitHub and the LLM stubbed. The workflow itself hasn't run yet, and there's no public server yet.

## Tech and code

Java 25, Spring Boot 4, Spring AI 2, PostgreSQL 17 with pgvector, Flyway, plain SQL with `JdbcClient`, Testcontainers, Docker, GitHub Actions. Embeddings run locally (all-MiniLM-L6-v2). There's no message broker: at this volume Postgres is enough, and the review state already lives there.

Code is in `backend/src/main/java/io/github/rahu09/prreviewer/`, grouped by feature. Good places to start:

| To see | Open |
|---|---|
| One review, step by step | `review/ReviewOrchestrator` |
| The queue: claiming, daily cap, fenced writes | `queue/JdbcReviewRequestRepository` |
| Retries, crash recovery, graceful shutdown | `queue/ReviewWorker` |
| The diff parser | `context/DiffParser` |
| What happens to the model's answer | `publishing/FindingValidator` |
| Posting once | `publishing/ReviewPublisher` |
