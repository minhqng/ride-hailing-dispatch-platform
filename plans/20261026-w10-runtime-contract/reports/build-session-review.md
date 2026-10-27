# Build-session review and test-quality audit

Scope: the runtime diff from documentation checkpoint
`32bac4ceebdda5d09b314dec20ba9ac276f7d942`, including shared security/transport,
Driver acceptance/receipts/relay, Trip command persistence/cleanup, Gateway routes,
Android repository/session behavior and additive migrations. This is an implementation
self-review, not the required next-session independent review or deployment approval.

The review used the installed ak-code-review base/API checks and ak-test behavior-first
principles. It followed identity and assignment through each real entry point, local
transaction boundaries, immutable command bindings, expected versions, retry ownership,
broker settlement, nullable compatibility fields and Android callback invalidation.
Production authentication/fixture paths were inspected separately from test setup.

Confirmed issues repaired during the build:

- Acceptance/release sharing a global UUID namespace could let a mobile operation
  shadow a service operation. Driver and Trip runtime receipt keys now include
  business kind. A real HTTP/database test deliberately reuses a UUID across kinds.
- An acceptance-only Driver revision after release preparation could prevent exact
  compensation. Under the existing row lock/CAS, release accepts only the known
  same-reservation acceptance revision; it still rejects ON_TRIP and newer ownership.
- A character-bounded correlation could exceed the broker UTF-8 byte limit after
  committing a fact. Validation now enforces both limits before mutation.
- The new Driver outbox downgrade initially acquired an outbox lock before aggregate
  writers drained. Four existing concurrency probes failed. Down now uses the
  established drivers/history/outbox order and checks committed data after the locks.
  Runtime-table downgrades also lock before their data-retention guards. Existing
  migration concurrency assertions were not edited; the focused 11-test rerun passed.
- The exact Trip-owned table inventory needed the new operation table. The strict
  expected set was extended rather than replacing or weakening the ownership check.
- Stale host comments and module docs were corrected to describe configured bearer
  validation and guarded runtime interfaces. Canonical requirements were not changed.
- Session invalidation initially fenced late Trip responses but missed suspended
  Driver identity/offline callbacks. Cancellation checks now precede identity mutation,
  error publication and offline navigation; focused tests cover both late callbacks.

Test selection reused existing domain, Saga/capture, inbox/source fences, Driver
release/lifecycle/Redis and W09 startup/recovery tests. Seven new backend cases span
the newly connected paths, with deterministic faults at actual durable boundaries.
Android repository tests now inspect real Retrofit requests instead of asserting that
an endpoint is unpublished; five new ViewModel cases cover truthful state and invalidation.
No sleeps were introduced to fake concurrency, no skipped tests were added, and no
failure was waived. Superseded failing/interrupted logs are retained separately from
the final gate and excluded from its totals.

Security checks reuse the existing JWT validator, exact configured service subjects,
current server-owned session grants, HTTPS outside Development, redirect rejection,
parameterized SQL, owned databases and narrow safe response projections. Operation
UUIDs are business identities, never credentials. Broker producer ownership still
requires separately provisioned credentials/topic ACLs; envelope fields do not prove
trust. No credentials, test tokens or secret-source values are included in this report.
The repository's tracked-file/high-confidence-token secret scan passed on staged source.

Known limits retained by explicit scope: Start always fails the production pickup gate;
Identity issuance/session provisioning is a team dependency; live relay remains off;
real-device execution is unavailable. Android lint has zero errors and 30 warnings,
including the new EmptySuperCall warning on ViewModel cleanup, consistent with the
existing cleanup pattern. No optional lint cleanup was used to broaden this repair.

The immutable candidate must receive a fresh independent review before any W10 PR,
merge or deployment. Passing this build's tests does not satisfy that barrier.
