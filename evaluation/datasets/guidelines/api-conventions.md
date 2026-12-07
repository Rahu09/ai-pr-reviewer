# API conventions: order-service-demo

Rule IDs are stable; see `engineering-guidelines.md` for the index of all rule files.

## API-01 Resource paths use plural nouns
Severity: LOW
Paths name collections with plural nouns (`/orders`, `/orders/{id}`). Verbs belong in the HTTP method, not the path. Actions that are not CRUD use a sub-resource (`POST /orders/{id}/cancel`).

## API-02 Use accurate HTTP status codes
Severity: MEDIUM
`POST` that creates a resource returns `201 Created` with a `Location` header. Unknown resources return `404`, invalid input `400`, and a conflict with the current state of a resource `409`. Never return `200` for a request that did not do what was asked.

## API-03 Collection endpoints must be paginated
Severity: HIGH
Any endpoint that returns a collection takes `page` (zero-based) and `size` (default 20, maximum 100) and returns a page object with `items`, `page`, `size` and `total`. Returning every row of an unbounded table is not allowed, because the response grows with the data and will eventually exhaust memory or time out.

## API-04 Validate every request body
Severity: HIGH
Request bodies are records annotated with Bean Validation (`@NotBlank`, `@Positive`, ...) and bound with `@Valid`. Controllers never trust unvalidated input.

## API-05 Validate path and query parameters
Severity: MEDIUM
Query and path parameters have explicit bounds: required text is `@NotBlank`, numbers have `@Min`/`@Max` or are clamped in the service, and a value out of range is a `400`, not a silent default or a `500`.

## API-06 Order IDs in paths are typed UUIDs
Severity: LOW
Order IDs in paths are bound as `UUID`, never as `String`, so a malformed ID is rejected with `400` before any code runs. Customer IDs are opaque strings issued by the identity provider and stay `String`.
