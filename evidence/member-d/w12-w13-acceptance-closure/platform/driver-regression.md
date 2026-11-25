> Historical record corrected during Phase 2 repair. See the superseding [correction ledger](../../phase2-review-repair/historical-evidence-corrections.md). Original bytes remain in the repair snapshot.

# Full Driver regression (D-W14-12)

## Layers

| Layer | Scope | Result |
|---|---|---|
| JVM_CONTRACT | Domain/data/presentation/app unit suites, including Driver lifecycle, idempotency, unknown outcomes, tracking gates, payment projection | PASS (701 tests, 0 failures — see `validation/validation-summary.json`) |
| COMPOSE_FIXTURE | Instrumented Compose screens and ViewModels with typed fixtures, including Driver Home/Trip, PIN states, accessibility, resize | PASS (192 tests, 0 failures in final runs) |
| REAL_OS_PLATFORM | API 36 force-stop harness, permission/FGS harness, real IME/insets, window resize | PASS where executed; see permission/FGS docs |
| REAL_AUTHENTICATED_BACKEND | Live Offer/Accept/Start/Complete, PIN verification, payment | NOT_RUN (no identity/session, no challenge service, offer wire absent) |

## Driver lifecycle cases covered locally

- offline/available/reserved/on-trip status mapping and actions;
- go-online permission and FGS prerequisites;
- offer query/refresh/error states (query-only);
- accept → trip screen (fixture);
- start disabled without verification, enabled only with Verified and current
  assignment/payment/version;
- complete idempotency and terminal payment projection;
- unable-to-pickup confirmation and rescue state;
- session invalidation, superseded assignment, unknown outcome reconciliation;
- tracking state truthfulness and recovery-required path;
- process destruction for OFFER/ACCEPTED/READY_TO_START/IN_PROGRESS.

## Not represented as service success

- Offer Accept/Reject: `NOT_INSTRUMENTED` (no wire).
- VerifyPickupPin: absent.
- Positive Start: backend returns 412 for every Start.
- Live Driver/Trip reads: fixture authority, labeled in every summary.
