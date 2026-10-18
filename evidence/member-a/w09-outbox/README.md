# A W09 — Trip transactional Outbox

Base: C-W11 `2c95cf2` (includes A-W08). Trip owns its local PostgreSQL outbox.
RHI-006 / RHL-004: all authoritative Trip revisions stage NotificationRequested
in the same SaveChanges transaction, including CreateRide's idempotency claim.
No-op saves do not create a second intent. Saga commands are added in W10.
Notification carries only a refetch signal; no client-side Trip truth.

## Recovery design

Stable SHA-256-derived UUID per Trip + semantic intent. Relay locks one due row
with FOR UPDATE SKIP LOCKED, bounded publish, shared C mandatory routing/confirm.
Only positive confirmation marks PUBLISHED. Nack, return and unknown remain
PENDING with bounded backoff and persisted attempt/error metadata. A crash after
confirm rolls back the mark and republishes the same identity. No deletion.
Trace headers and business lineage survive restart. TripOutbox.InspectAsync
returns pending count/oldest age/attempts/failed pending count; Meter counters
export publish attempts/failures. Worker supervises publisher and subscriptions.

## Reproduction

Official SDK container: `dotnet test tests/Trip.Tests -c Release` from backend.
TripOutboxTests use real PostgreSQL; confirm/crash replay uses real RabbitMQ.
FaultPointProvider is injected only by tests, with bounded barriers; no remote
arming route. BeforePublish proves committed rows survive relay death; shared
AfterConfirmBeforeMark proves duplicate transport identity after lost mark.

## Review gates

C must independently rerun REL-04/05 and review ACK/outbox boundary before merge.
No human peer rerun is claimed by automated tests. Production Identity and B's
remote Driver command endpoint remain separate dependencies. No new Rider UI.
