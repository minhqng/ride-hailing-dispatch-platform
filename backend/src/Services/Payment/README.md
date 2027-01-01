# Payment service

Transactional payment simulator driven by the Trip saga. It runs authorize,
capture and void operations against a configurable fake provider; no real money
or external provider is involved. (The Rider-facing online checkout is the
sandbox inside Trip, not this service.)

- **Database:** `payment_db` (role `payment_app`), tables for operations,
  events and the outbox. Schema: [payment-schema.sql](Persistence/payment-schema.sql).
- **Messaging:** consumes `payment.commands.v1`; publishes `payment.<EventName>`
  to the shared events exchange.

## Behaviour

- Trip creates the `operationKey` and stores it before sending a command. The
  same key always returns the same result; reusing it with a different trip,
  type, amount, currency or authorization reference is a conflict.
- Events `PaymentAuthorized`, `PaymentAuthorizationFailed`, `PaymentCaptured`,
  `PaymentCapturePending`, `PaymentRequiresReview`, `PaymentVoided` are written
  in the same transaction as the state change and published through the outbox
  (marked sent only after broker confirm; stable message ids).
- Capture gets three provider attempts in total. A failure on the last attempt
  moves the operation to `REQUIRES_REVIEW`. Trip completion never depends on
  capture succeeding.
- `PENDING` / `CAPTURE_PENDING` mean "still checking", never a definite failure.
- Amounts come from Trip's locked fare, never from the mobile client.

## Development routes

Available only in Development, with PostgreSQL configured:

- `POST /dev/payment/operations/{key}` with a provider `mode` (`SUCCESS`,
  `DECLINE`, `TRANSIENT_503`, `TIMEOUT_BEFORE_EFFECT`, `TIMEOUT_AFTER_EFFECT`,
  `SLOW_SUCCESS`), `GET .../{key}`, `GET /dev/payment/operations`.
- `GET .../{key}/reconcile` reads the stored outcome; `POST .../{key}/retry`
  re-runs pending work under the same key.

## Configuration and operations

- `ConnectionStrings:Payment` (or `Database:Host/Name/Username/Password`),
  `Messaging:Enabled` + `Messaging:*`.
- The schema is created automatically only in Development/Testing. In Production
  apply `payment-schema.sql` once (see [docs/operations.md](../../../../docs/operations.md#63-payment-and-notification-schemas)).
- Smoke tests on a disposable Compose project: `python scripts/test/payment-smoke.py`
  (kills and restarts Payment) and `python scripts/test/payment-messaging-smoke.py`.

Tests: `backend/tests/Payment.Tests`.
