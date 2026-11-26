# Automated accessibility coverage

All new checks reuse W14AccessibilityCheckSupport, production composables,
RideHailingTheme and the existing evidence writer. Only
CheckExecutedAndPassed passes the ordinary assertion. Tool failure, unknown
fixture label, not-executed result and findings fail. Existing genuine 24dp
negative control and outcome classification controls remain unchanged.

| Core surface | New state families | Honest scope |
|---|---|---|
| Login | Empty/disabled, enabled, loading, recovering, error | Production content with synthetic account fixture |
| Rider Booking | Editing with fallback, submitting, checking existing, offline/same-key retry, validation error | Native map excluded via documented unavailable override; no CreateRide E2E |
| Rider Matching | Matching, loading, RECOVERING, offline, UNKNOWN, cancel conflict | Existing authoritative-state presentation; no backend transition simulated as proof |
| Driver Home | AVAILABLE, loading, error, unknown/reconciling, offline | Permission/tracking and backend availability remain separate |
| Driver Offer | Ready reference, loading, empty, error, conflict/expired, refreshing | Actual query-only surface; no invented Accept/Reject command UI |
| Driver Pickup PIN | Empty/disabled, filled/masked/enabled, host-disabled, error | Isolated component; clear PIN is not persisted and no verification succeeds locally |
| Driver Trip | Unverified, verified fixture, loading, UNKNOWN, network error, conflict, superseded/recovering, IN_PROGRESS | Existing state model and guard; fixtures do not prove actual verified challenge or Start |
| Trip Detail | Actual inline placeholder content | Completeness, loading/error and real detail data absent; no fake state model added |

40 new cases cover distinct meaningful branches without duplicating every
equivalent permutation. Existing three smoke cases, negative control and outcome
tests remain. ATF now throws for WARNING as well as ERROR findings, with root
checking retained. No category is suppressed. This strengthens the foundation's
previous ERROR threshold; it does not claim exhaustive contrast or traversal
compliance. The [Android guidance](https://developer.android.com/develop/ui/compose/accessibility/testing)
also requires manual service testing; automated PASS is not TalkBack acceptance.

Fresh XML totals, failures and device profile are recorded in validation-summary.md.
