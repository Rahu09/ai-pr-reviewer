# Error handling: order-service-demo

Rule IDs are stable; see `engineering-guidelines.md` for the index of all rule files.

## ERR-01 Return problem details, never stack traces
Errors are rendered as RFC 9457 `ProblemDetail` responses by one `@RestControllerAdvice`. Responses never contain stack traces or internal class names.

## ERR-02 Never swallow exceptions
Do not catch an exception and ignore it, return a default, or only log it when the caller needs to know about the failure. Either handle it in a way that is visible to the caller, or let it propagate to the central handler. An empty `catch` block, or a `catch` that hides the failure behind a success response, is a defect.

## ERR-03 Domain failures use specific exception types
Business failures are signalled by specific, named exceptions (`OrderNotFoundException`, `OrderStateException`), each mapped to a status code in the central handler. Do not throw or map generic `RuntimeException` or `IllegalStateException` for domain failures.

## ERR-04 Every domain exception is mapped in the central handler
When a change introduces or starts throwing a domain exception, `ApiExceptionHandler` maps it to a status code in the same change. An unmapped domain exception reaches the client as a `500`, which hides a client error behind a server error.

## ERR-05 Fail fast on invalid state
Records reject invalid values in their compact constructor (`Objects.requireNonNull`, range checks), and state transitions check the current state before changing it. An object in an impossible state must not be constructible.
