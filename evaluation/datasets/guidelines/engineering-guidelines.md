# Engineering guidelines: order-service-demo

Each rule has a stable ID. Reviewers cite the ID, so never renumber a rule; add a new one instead.

The rules are split over four files:

| File | Prefixes | What it covers |
|---|---|---|
| `engineering-guidelines.md` (this file) | COD, SEC, TST | General coding, security and testing rules |
| `api-conventions.md` | API | HTTP paths, status codes, pagination, input validation |
| `error-handling.md` | ERR | Exceptions, problem details, failing fast |
| `architecture-decisions.md` | ARC | Layering, records, dependencies |

## COD-01 Never return null
A method that may have no result returns `Optional<T>` for a single value and an empty collection for many. Never return `null` and never call `Optional.orElse(null)`. Callers handle the empty case explicitly, usually with `orElseThrow` and a domain exception, so a missing value becomes a `404` or `409` instead of a `NullPointerException` and a `500`.

## COD-02 Money is BigDecimal
Prices, totals and discounts use `BigDecimal`, compared with `compareTo`, never `double` or `float` and never `equals` (which also compares the scale).

## COD-03 Comments must match the code
A comment or Javadoc that claims a check, guarantee or behaviour the code does not implement is a defect, because readers and reviewers trust it. When the code changes, the comment changes in the same commit; when they disagree, fix whichever is wrong.

## SEC-01 Never log personal data or secrets
Logs never contain request bodies, customer identifiers, tokens or keys. Log the order ID and the outcome instead.

## TST-01 Every new endpoint has tests for success and failure
A new endpoint comes with at least one test for the success path and one for an expected failure (not found, invalid input or conflict).

## TST-02 A bug fix comes with a regression test
A change that fixes a bug adds a test that fails without the fix. The test asserts the observable behaviour (status code, response body, thrown exception), not internal details.
