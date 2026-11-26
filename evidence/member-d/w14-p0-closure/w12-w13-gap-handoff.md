# W12 and W13 acceptance audit

Audited at the preserved PR #104 head plus local closure changes. Historical
evidence is cited as historical; fresh totals belong to validation-summary.md.
No W12 business feature or W13 process harness is implemented in this phase.

## W12 task matrix

| Task | Classification | Existing implementation/proof and remaining requirement |
|---|---|---|
| D-W12-01 | TEAM_DEPENDENCY | Rider challenge issuance/display with A is absent; do not invent a challenge. |
| D-W12-02 | DONE_AND_PROVEN | Isolated PickupPinEntry numeric filtering, masking, labels, clearing and fail-closed submit; existing component tests. Production wiring still depends on verification contract. |
| D-W12-03 | TEAM_DEPENDENCY | No VerifyPickupPin transport/endpoint. DriverTripEndpoints.cs still refuses Start with 412 PICKUP_VERIFICATION_REQUIRED. |
| D-W12-04 | D_IMPLEMENTATION_MISSING | Unverified/Verifying/Verified/Failed local model exists. Wrong/Expired/Revoked presentation requires agreed server codes and integration. |
| D-W12-05 | TEAM_DEPENDENCY | Duplicate verified response requires actual canonical verification result; no local success substitute. |
| D-W12-06 | TEAM_DEPENDENCY | TripStartGuard and reservation/round invalidation tests protect local outgoing commands. Production canonical Verified snapshot/positive Start proof absent. |
| D-W12-07 | DONE_AND_PROVEN | Original bb94f13 context binding invalidates reservation, round and driver changes; source preserved. Server Rescue/revoked challenge proof remains a team dependency. |
| D-W12-08 | D_TEST_PROOF_MISSING | Component remember-only input is cleared on genuine Activity recreation. Driver READY_TO_START actual process kill/refetch not demonstrated. |
| D-W12-09 | D_TEST_PROOF_MISSING | Historical local Logcat/source scan exists. Fresh full Android/backend/FCM privacy walk with C remains required. |
| D-W12-10 | DONE_AND_PROVEN | Existing keyboard tests assert visible IME and action bounds, with historical mutation proof removing imePadding. Full authenticated flow remains unproven. |
| D-W12-11 | TEAM_DEPENDENCY | Wrong/expired/revoked/replay/superseded and successful Start/Complete require server challenge lifecycle. |
| D-W12-12 | DONE_AND_PROVEN | Existing component semantics tests plus expanded strict accessibility cases. Not manual TalkBack. |
| D-W12-13 | D_TEST_PROOF_MISSING | Local matrices/evidence retained; canonical integration/device evidence not complete. |

Sources: [PIN matrix](../w12-pin/matrix.md), [safety matrix](../w12-safety/matrix.md),
PickupPinEntry.kt, DriverTripViewModel.kt, TripStartGuard.kt and
backend/src/Services/Trip/Api/DriverTripEndpoints.cs. No backend file changed.
The original source's historical claim that Identity is a health-only stub is
not adopted as current evidence; the relevant verified blocker is absent PIN
verification and the explicit 412 guard.

## W13 task matrix

| Task | Classification | Current evidence and minimum missing case |
|---|---|---|
| D-W13-01 | DONE_AND_PROVEN | Existing w09-process-kill-proof.ps1 distinguishes healthy pidof absence, transport error, malformed output and timeout; selects one serial and verifies cleanup. Historical wrapper contract includes failure controls. |
| D-W13-02 | TEAM_DEPENDENCY | MATCHING receipt shows new PID, same marker, fixture refetch and zero create/cancel. Repeat against authenticated A-owned service. |
| D-W13-03 | TEAM_DEPENDENCY | RECOVERING receipt has the same genuine force-stop boundary, but SharedPreferences authority fixture; real Rescue recovery with A/B missing. |
| D-W13-04 | TEAM_DEPENDENCY | AVAILABLE stopped and active-FGS receipts show real new PIDs. Active case records OS location FGS before kill and verified absence after relaunch; production Driver/session authority remains unproven. |
| D-W13-05 | D_IMPLEMENTATION_MISSING | OFFER/ACCEPTED process-death scenarios are not in the harness ValidateSet. Add separate offer query and accepted-assignment fixtures; canonical Accept replay needs B-owned command wiring. |
| D-W13-06 | D_TEST_PROOF_MISSING | READY_TO_START process-death case missing. Must clear entered PIN and refetch current reservation/round/challenge; never restore local Verified. |
| D-W13-07 | D_TEST_PROOF_MISSING | The existing IN_PROGRESS receipt explicitly says RIDER fixture session and RiderActiveTrip recovery plan. It is not Driver IN_PROGRESS proof. Add Driver session and assignment refetch, with Start/Complete counters. |
| D-W13-08 | DEVICE_DEPENDENCY | Existing PlatformNavigationBehaviorTest exercises gestures/dialog/back/loading with command counters. Fresh API 36 presentation suite now passes navigation cases; authenticated/device acceptance remains separate. |
| D-W13-09 | DEVICE_DEPENDENCY | Existing PlatformInsets tests and PIN IME tests assert real bounds. Fresh API 36 suite passes existing insets/IME checks at short/wide dimensions; a complete physical portrait/landscape matrix remains open. |
| D-W13-10 | DEVICE_DEPENDENCY | Existing in-place resize and explicit recreation are distinct. New Booking recreation extends coverage. Fresh API 36 >=600dp Booking and OS-FGS resize receipts are indexed in the validation summary; canonical full-device acceptance remains open. |
| D-W13-11 | D_TEST_PROOF_MISSING | RecoveryRequired and foreground-only gates have local tests; active-FGS force-stop proves no ghost service. It does not demonstrate an OS-rejected illegal background start. |
| D-W13-12 | D_TEST_PROOF_MISSING | Historical five summaries and XML retained, with the Rider/Driver distinction corrected here. Missing cases must be added before canonical closure. |

## Phase 2 exact-test plan

1. Add Driver OFFER query-only force-stop scenario: new PID, same session epoch,
   canonical offer refetch, zero Accept/Reject; repeat authenticated when B wire exists.
2. Add Driver ACCEPTED: same trip/reservation/round after refetch, zero replayed
   Accept/Start/Complete. Include superseded-assignment response control.
3. Add Driver READY_TO_START: enter synthetic PIN, force-stop, verify no clear PIN
   restored, query current verification and fail closed for stale challenge. Real
   Verified response and positive Start require A's verification contract.
4. Add genuine Driver IN_PROGRESS: preserve only recovery identity, refetch under
   Driver session, assert zero Start/Complete replay and truthful tracking status.
5. Re-run the existing API 36 navigation, insets and resizable test classes rather
   than duplicating the historical 111-case suite. Record measured window dp,
   gesture navigation mode, visible IME and repository mutation counts.
6. In an isolated API 36 emulator, verify visible legal FGS start, background
   transition, session switch, permission revocation and stopped-process recovery.
   OS background rejection remains NOT_RUN until actually observed through a
   supported test mechanism. Do not execute this on an everyday device.
7. Authenticated A/B/C walkthrough: Rider PIN issuance, wrong/expired/revoked and
   replay rejection, current verified snapshot, Start and Complete, privacy scan.
   No fabricated endpoint or local authority is an acceptable substitute.

No W15 benchmark, W16 tagging, backend deployment or production relay activation
is part of this handoff. W12/W13 source and canonical acceptance remain PARTIAL.
