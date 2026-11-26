# Manual TalkBack status (D-W14-03/04)

Status: **NOT_RUN**. No human observer with a supported TalkBack session was
available in this session. Automated semantics and accessibility tests are not
recorded as a manual walk.

## Rider checklist (execute manually)

1. Enable TalkBack; open Rider Home.
2. Verify reading order: screen title, active trip, primary booking action.
3. Verify every control has a meaningful label and role.
4. Move focus through the booking form; every field is reachable and editable.
5. Submit with an error; verify the error is announced and focus moves to it.
6. Active trip: status is understandable without color; Cancel flow announces
   the dialog and both actions.
7. PIN display (when A delivers it): PIN is read once on request, not
   announced on entry; no PIN in notification or log.
8. Map-independent alternative: pickup/dropoff facts are readable as text.
9. Completion/receipt: amount/status announced; no color-only state.

## Driver checklist (execute manually)

1. Driver Home: go-online eligibility and permission rationale announced.
2. Permission denial: rationale and Settings path announced.
3. Offer: identity/expiry readable; Accept/Reject not inferred from color.
4. Trip: Start disabled reason announced; PIN field labeled and masked.
5. Unable-to-pick-up confirmation: both actions reachable and announced.
6. In-progress tracking status announced; recovery action reachable.
7. Completed: payment status announced.
8. Large font (1.3/2.0) and landscape: critical actions remain reachable.

## What was proven automatically instead

- `CoreScreenAccessibilityTest`, `W14AccessibilityFindingsSmokeTest`,
  `CompactRecoveryActionTest`, `PickupVerificationStatusTest`.
- Semantics/strict a11y checks in the final 192-test connected runs.
- These are necessary but not sufficient for D-W14-03/04.

Owner action: schedule a manual TalkBack walk on an authorized device and
attach the completed checklists to this directory.
