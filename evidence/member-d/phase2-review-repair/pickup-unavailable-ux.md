# Production pickup verification UX (F-03 §17)

## Problem

Production `DriverTripScreen` instructed the Driver to “Enter the rider's pickup PIN…” but the PIN component is not hosted in production and no canonical PickupChallenge transport exists; R8 strips the component. The instruction implied a verification action that cannot be performed.

## Change

`android/presentation/.../driver/trip/DriverTripScreen.kt` (Unverified state only):

```text
Pickup verification is currently unavailable. Start Trip stays unavailable until server verification is available.
```

- The text is rendered with the existing `testTag("pickup_verification_message")` and accessible body-small styling.
- `PickupPinEntry` is still not hosted; no PIN input, submit or IME action exists on the production screen.
- The server-authoritative guard is untouched: Start requires `PickupVerificationState.Verified` and `canStart`; without challenge authority the primary action stays disabled.
- The isolated PIN component and its seven-state presentation remain for the A/B-owned challenge contract.

## Regression test

`PickupVerificationStatusTest.productionUnavailableScreenDoesNotInviteNonfunctionalPinEntry` renders the real `DriverTripScreenContent` with `PickupVerificationState.Unverified` and asserts:

- the honest unavailable message exists;
- `driver_trip_primary_button` is not enabled;
- `pickup_pin_input` / `pickup_pin_submit` do not exist;
- the old “Enter the rider's pickup PIN…” copy is absent.

`PickupVerificationStatusTest` still asserts seven distinct state messages. Connected receipts: presentation suite execution (see validation summary).

## Scope boundary

A's PickupChallenge model/issuance/verify transport and positive StartTrip remain team dependencies; no client-side verification was invented.
