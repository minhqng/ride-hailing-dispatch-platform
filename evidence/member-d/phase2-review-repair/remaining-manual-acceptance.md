# Remaining manual and external acceptance (F-06 §28)

| Item | Status | Notes |
|---|---|---|
| Rider TalkBack walkthrough | `TALKBACK_RIDER: NOT_RUN` | Human observer required; scripted accessibility checks are not a substitute |
| Driver TalkBack walkthrough | `TALKBACK_DRIVER: NOT_RUN` | Manual acceptance remains pending |
| `D_MANUAL_ACCEPTANCE_PENDING` | `YES` | Cannot be closed without a genuine human acceptance session |
| Landscape IME (fullscreen/extract behavior) | `NOT_PROVEN` | Historical limitation stands; no new meaningful text-entry evidence resolves it. No production keyboard policy was changed for an emulator |
| Two-device authenticated E2E | `NOT_RUN` | Requires A/B/C runtime + Identity + relay; no production credentials exist in this environment |
| Authenticated Android Accept against a live backend | `NOT_RUN` | No authenticated backend/credential; the adapter is exercised against the actual server wire contract via MockWebServer only |
| Production relay (B) | `NOT_AUTHORIZED` | Out of scope; no push or configuration change |
| Remote GitHub Actions | waived | Billing waiver stands (see project memory); no CI green is claimed |

## Manual walkthrough checklists (prepared for the acceptance session)

### Rider TalkBack (current screens)

1. Launch → Login: focus order field → field → primary action; every control announces a role/label; error text is announced.
2. Booking: pickup/dropoff inputs and map fallback announce state; submit announces busy state once.
3. Active Trip: status changes are announced without repeated verbosity; cancel/retry actions are reachable and labeled.
4. History: list rows announce trip identity and state.

### Driver TalkBack (current screens)

1. Driver Home: permission card, service state, Go Online/Offline and active-trip card announce label + state; the active-trip affordance opens the trip.
2. Offer: current Offer content announces; Accept is absent or announces unavailable (fail-closed).
3. Trip: state chip, trip identity, payment and Start disabled semantics are announced; the verification-unavailable message is announced; no PIN entry is offered.
4. Error/offline states announce a recovery action.

Each step must be observed by an authorized human with the real device; results are not fabricated here.
