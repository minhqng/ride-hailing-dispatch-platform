# W4 Payment / Notification review

Payment operation state has private setters and guarded intent methods. The
Payment ledger rejects capture/void without matching trip/amount/currency
authorization, competing terminal operations, and new authorization after an
existing operation. Retry the same operationKey; conflicting fingerprints fail.

PostgreSQL uses a transaction-scoped advisory lock for the small W4 simulator
ledger. Check, state update and simulated provider result commit atomically.
This deliberately serializes operations; it is not a throughput claim or a real
remote payment provider. TIMEOUT_AFTER_EFFECT commits the result before HTTP 504;
a restart/retry reads the same provider effect. BEFORE_EFFECT remains pending.

Tests include all six documented provider mode strings over HTTP, non-development
endpoint gating, persisted restart/replay, concurrent same-key requests and
capture-vs-void races. Notification uses its own role: real Trip/Payment database
connections must be denied, with unchanged sentinel business rows. No FCM yet.

## Receipt contract draft for A/D review

Expose payment status, Trip/Fare snapshot amount and currency, receipt/result
labels, and capture pending/requires-review explicitly. No provider secrets.
Trip remains the lifecycle authority; Payment cannot revert COMPLETED. This dev
adapter does not yet receive authoritative Trip completion events; Saga integration
and the public receipt API are later work and are not claimed by these tests.

## Evidence status

Local XML/YAML/whitespace/secret checks only. Build, all backend tests, real
PostgreSQL/RabbitMQ and Compose smoke are run in PR Actions. Record the actual run
links and conclusions after execution. A/B/D second review remains pending.
