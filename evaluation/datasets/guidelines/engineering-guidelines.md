# Engineering guidelines: order-service-demo

Each rule has a stable ID. Reviewers cite the ID, so never renumber a rule; add a new one instead.

Each rule also has a severity on the line under its heading: `HIGH` (wrong results, lost or corrupted data, security or privacy leaks, outages), `MEDIUM` (wrong behaviour in edge cases, a broken error contract, missing validation or tests) or `LOW` (conventions and structure with no direct effect on behaviour). A review comment based on a rule is never ranked below the rule's severity.

The rules are split over four files:

| File | Prefixes | What it covers |
|---|---|---|
| `engineering-guidelines.md` (this file) | COD, CON, SEC, TST | General coding, concurrency, security and testing rules |
| `api-conventions.md` | API | HTTP paths, status codes, pagination, input validation |
| `error-handling.md` | ERR | Exceptions, problem details, failing fast |
| `architecture-decisions.md` | ARC | Layering, records, dependencies |

## COD-01 Never return null
Severity: MEDIUM
A method that may have no result returns `Optional<T>` for a single value and an empty collection for many. Never return `null` and never call `Optional.orElse(null)`. Callers handle the empty case explicitly, usually with `orElseThrow` and a domain exception, so a missing value becomes a `404` or `409` instead of a `NullPointerException` and a `500`.

## COD-02 Money is BigDecimal
Severity: HIGH
Prices, totals and discounts use `BigDecimal`, compared with `compareTo`, never `double` or `float` and never `equals` (which also compares the scale).

## COD-03 Comments must match the code
Severity: MEDIUM
A comment or Javadoc that claims a check, guarantee or behaviour the code does not implement is a defect, because readers and reviewers trust it. When the code changes, the comment changes in the same commit; when they disagree, fix whichever is wrong.

## COD-04 Money division uses scale 2 and HALF_EVEN
Severity: HIGH
Dividing or splitting money always passes an explicit scale of 2 and `RoundingMode.HALF_EVEN`: `amount.divide(n, 2, RoundingMode.HALF_EVEN)`. A plain `divide(n)` throws `ArithmeticException` for amounts like 10.00 / 3, and `HALF_UP` is not our rounding. When an amount is split into parts, the parts must add up to the original: the remainder cent goes to the last part.

## COD-05 Compare boxed numbers and strings with equals
Severity: HIGH
`Integer`, `Long` and other boxed numbers, and `String`s, are compared with `equals` (or unboxed to `int`/`long` first), never with `==`. `==` compares references: it happens to work for small cached values such as `Integer` between -128 and 127, so tests pass and production fails with larger numbers.

## COD-06 Business dates are UTC
Severity: MEDIUM
A business date (a "day" of orders, a report date) is derived from an `Instant` with `ZoneOffset.UTC`: `instant.atZone(ZoneOffset.UTC).toLocalDate()`. Never use `ZoneId.systemDefault()` or `LocalDate.now()` without a zone, because the result then depends on the server's time zone.

## COD-07 Never modify a collection while iterating over it
Severity: HIGH
Removing from or adding to a collection inside a for-each loop over that same collection throws `ConcurrentModificationException` (except by accident on the second-to-last element). Use `removeIf`, a stream filter or an explicit `Iterator.remove()`.

## CON-01 Shared state uses one atomic operation per update
Severity: HIGH
Singleton beans are called from many request threads at once. A read-modify-write or check-then-act on shared state (`get` then `put` on a map, `if (!containsKey) put`) is a race even on a `ConcurrentHashMap`. Do each update in one atomic call: `compute`, `merge`, `putIfAbsent`, or an `Atomic*` type.

## SEC-01 Never log personal data or secrets
Severity: HIGH
Logs never contain request bodies, customer identifiers, tokens or keys. Log the order ID and the outcome instead.

## TST-01 Every new endpoint has tests for success and failure
Severity: MEDIUM
A new endpoint comes with at least one test for the success path and one for an expected failure (not found, invalid input or conflict).

## TST-02 A bug fix comes with a regression test
Severity: MEDIUM
A change that fixes a bug adds a test that fails without the fix. The test asserts the observable behaviour (status code, response body, thrown exception), not internal details.
