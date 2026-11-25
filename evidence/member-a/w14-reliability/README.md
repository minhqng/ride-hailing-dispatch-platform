# A W14 — Reliability validation from the Trip producer view

**Status: PARTIAL / PARTLY EXECUTED (2026-11-25).**
The reliability test folder executed 5/5 in the working tree, and the separate
producer probe in `w14-rabbit-node-loss/` retained a bounded broker-profile run
(node killed mid-dispatch -> row PENDING, retry same MessageId -> PUBLISHED, 0
false SENT, 1 delivery/0 duplicates). A full backlog/reconnect invariant audit
and any whole-system HA claim remain OUT OF SCOPE and are not made here. C's
W14 RabbitMQ run is broker evidence only; it is not an A producer proof.

## Scope

- **REL-14:** RabbitMQ node loss; Trip/outbox committed locally before node
  failure; publisher confirm observed; no false `PUBLISHED`.
- **REL-15:** backlog/reconnect followed by a final invariant audit.
- **RHI-006 / RHL-004:** one logical effect per operation; Outbox work
  eventually progresses or remains visibly pending.
- A-W14-01 producer review, A-W14-02 Outbox re-run during node loss, A-W14-03
  invariant audit after reconnect/backlog.

## Broker evidence already available (C-owned)

C's isolated three-node quorum profile PASS is retained at
`evidence/member-c/w14-rabbit-ha/runtime-local-20261125-r10/runtime-status.json`
and `summary.md`. It records one unknown publisher outcome, only positive
confirms counted as delivered, and a broker-only claim boundary. C explicitly
does not prove application-service reconnect or any Trip invariant.

## Current Trip producer semantics

| Area | Label | Current code |
| --- | --- | --- |
| Confirm-gated `PUBLISHED` | IMPLEMENTED | `TripOutbox.DispatchOneAsync` marks `PUBLISHED` only when `OutboxDispatch.ConfirmAsync` sees `PublishOutcome.Confirmed`; unknown/nack/unroutable stays `PENDING` with no `PublishedAt` |
| Stable message identity | IMPLEMENTED | SHA-256-derived UUID per Trip + semantic intent; relay retry republishes the same `MessageId` |
| Claim/relay safety | IMPLEMENTED | `FOR UPDATE SKIP LOCKED`; one row per dispatch; bounded 10-second publish |
| Crash before publish | IMPLEMENTED | Durable `PENDING` row after commit; test `Crash_after_commit_before_publish_restarts_from_durable_row` |
| Lost mark after confirm | IMPLEMENTED | Test `Confirmed_publish_before_durable_mark_republishes_same_identity_after_restart`; duplicate transport identity is expected |
| Unconfirmed outcomes | IMPLEMENTED | `Unconfirmed_attempt_stays_pending_with_stable_identity` covers unknown, nack and unroutable |
| Normal worker reconnect | OPEN | `TripMessageWorker` retries a disconnect twice, then exits; restart/orchestration behavior under prolonged node loss is unproven |
| Backlog telemetry | IMPLEMENTED | `TripTelemetry` gauges `outbox_pending_count`, `outbox_oldest_pending_age`, `saga_active_by_step`; counters `trip_created_total`, `trip_transition_rejected_total`, `trip_cancelled_total`, `saga_compensation_total`, `rescue_started_total`, `rescue_completed_total`; workflow-only tags, no PIN/identity. No scrape artifact |
| Node-loss producer run | OPEN | No retained A run combining Trip commit, broker kill, confirm observation and final DB readback |
| Final invariant audit | OPEN | No A-owned Trip invariant auditor or read-only audit output exists |

## What the A producer run must prove

1. Trip state and Outbox intent commit in one local transaction before any
   publish attempt.
2. Kill a broker node while the Trip relay is publishing. Record each outcome:
   confirmed, unknown, nack, unroutable. Only confirmed rows may be `PUBLISHED`.
3. No row may have `Status = PUBLISHED` with `PublishedAt` null, and no
   unconfirmed row may be marked published.
4. After reconnect, every committed intent eventually publishes or stays visibly
   `PENDING` with attempts/backoff/error; no row disappears.
5. A lost confirm/mark republishes the identical `MessageId`; duplicate
   transport is allowed but the consumer-side business effect remains one.
6. Run the invariant audit after backlog drain:
   - no duplicate logical Trip for one Rider/operation;
   - no terminal regression (COMPLETED/CANCELLED/MATCH_FAILED);
   - no conflicting current assignment/challenge;
   - no `ACTIVE`/`VERIFIED` pickup challenge after cancel/Rescue;
   - Outbox counts and oldest pending age are observable through
     `outbox_pending_count` / `outbox_oldest_pending_age`; attempt totals need
     the DB readback, since no scrape artifact is retained.
7. Record the hardware/topology/commit and keep the claim at the tested broker
   profile, not whole-system HA.

## Planned evidence

| Artifact | Path | State |
| --- | --- | --- |
| Run metadata, commit, topology | `evidence/member-a/w14-reliability/run-metadata.md` | PENDING |
| C broker-run citation and boundary | `evidence/member-a/w14-reliability/broker-evidence.md` | PENDING |
| Producer timeline and outcome table | `evidence/member-a/w14-reliability/producer-view.md` | PENDING |
| Trip Outbox test output | `evidence/member-a/w14-reliability/trip-outbox-tests.trx` | PENDING |
| Node-loss / reconnect log | `evidence/member-a/w14-reliability/reconnect-node-loss.txt` | PENDING |
| Outbox DB state readback | `evidence/member-a/w14-reliability/outbox-state.txt` | PENDING |
| Final invariant audit | `evidence/member-a/w14-reliability/invariant-audit.txt` | PENDING |
| Claim boundary | `evidence/member-a/w14-reliability/claim-boundary.md` | PENDING |

## Review and claim boundary

- C owns broker topology and the node-loss probe; A reviews only the Trip
  producer/outbox and final authority state.
- The current `TripMessageWorker` retry limit is an explicit open risk, not a
  proven reconnection guarantee.
- No claim of a green Core Gate, whole-system HA, live device/two-device proof
  or exactly-once transport/business effect.
- Do not copy C's `PASS` into an A producer `PASS`; A-W14-01/02 are PASS only
  within the bounded probe in `../w14-rabbit-node-loss/` (one Trip outbox row,
  one killed node, retained `run.json`). A-W14-03 remains PARTIAL because no
  full backlog/reconnect invariant audit was retained.
