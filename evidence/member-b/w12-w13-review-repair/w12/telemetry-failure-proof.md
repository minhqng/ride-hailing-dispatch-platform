# Telemetry failure proof

The original `Throwing_metric_listener_cannot_change_committed_reserve_or_release` regression fails against original W13 source: `validation/r3-before.log` records a synchronous listener exception escaping ReserveAsync. The retained independent probe separately inspected PostgreSQL: RESERVED, exact original ReservationId, one history row.

The repair boundary accepts only observer callbacks. Application/database work and cancellation remain outside it. Activity creation, completion/disposal, metric recording and logging are isolated; failure handling does not recursively emit telemetry. Safe metric recording remains enabled for ordinary observers.

Driver tests inspect actual PostgreSQL after reserve/release and query the original reservation. Matching tests use actual PostgreSQL and Redis, inject throwing counters/histograms, and verify stage commit, UNKNOWN finalization, exact reconciliation, conclusive RESERVED finalization and one command execution. Direct diagnostic queries must report the same ledger states. Additional integration tests inspect both Driver and Matching databases after a remote commit, including suppressed response followed by exact reconciliation.

Normal telemetry tests retain bounded outcome/reason/phase/stage labels. Candidate distance/age are frozen ranking evidence in trace events, without coordinates or new metric labels. Business exceptions still propagate.

## Ancillary correction to historical pickup checklist

The original W12 checklist's blanket prohibition on returning PIN to the Rider is incorrect. The canonical product explicitly permits authorized Rider PIN display. Prohibit PIN disclosure through generic diagnostics, logs, traces, notifications and unauthorized responses; preserve the authorized Rider display. This addendum does not implement a PIN service or change A/C ownership.

Operational trace retention and production access policies remain external deployment requirements, unverified here.
