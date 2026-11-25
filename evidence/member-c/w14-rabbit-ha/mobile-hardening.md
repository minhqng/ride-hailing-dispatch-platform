# W14 Mobile hardening review

This is a source/test review, not a device, Firebase or A/D sign-off claim.
Android Gradle tests were not run on this host; no APK or logcat evidence is
claimed.

## M01 — Notification payload/privacy final review

Code:

- `backend/src/Workers/Notification/NotificationSignal.cs` — ID-only signal,
  with `JsonUnmappedMemberHandling.Disallow`.
- `backend/src/Workers/Notification/FcmSender.cs` — v1 `message.data` only,
  no Android `notification` block, no account token or business status.
- `backend/src/Workers/Notification/NotificationPipeline.cs` — validates
  envelope identity and writes the inbox/business dedup rows in one local
  transaction.

Executed local checks:

- `W14PayloadPrivacyTests` — exact four-key data allowlist; account identifier
  absent; unknown `pickupPin`, `clearPin`, `pin`, `paymentSuccess`,
  `paymentStatus`, `assignedDriverId`, `authoritativeState` fields rejected.
- `FcmSenderTests` — data-only payload, no `notification` member, rotated OAuth
  token, error classification.
- `scripts/security/check-w14-release-privacy.py` — static source/Android/evidence
  scan, including no clear PIN or credential assignment in this evidence folder.

Not proven: a Firebase project/token, real device receipt, OEM background
behavior, or a human review of every structured log call site.

## M02 — Receipt/payment-state copy review with A/D

Existing source/tests reviewed:

| Concern | Source/test |
|---|---|
| Truthful capture/review states and `isSettled` | `android/domain/src/main/.../trip/PaymentReceiptState.kt`, `TripLifecycleDomainTest.kt` |
| `CAPTURE_PENDING` -> pending, `REQUIRES_REVIEW` -> review, `CAPTURED` -> settled | `android/data/src/main/.../TripSnapshotMapper.kt`, `RealTripRepositoryTest.kt` |
| Completed Trip does not roll back on capture delay/review | `DriverTripViewModelTest.kt` (`RHI-023`), `RiderDriverViewModelLifecycleConvergenceTest.kt` |
| User-visible copy | `DriverTripViewModelTest.kt` (`Payment pending/review`), `DriverTripScreenTest.kt` (`Payment: Pending Review`) |

No copy change was made. A/D review and a device run remain external.

## M03 — Fault/debug endpoint release-profile check

Executed local checks:

- `FaultPointTests` — production/release/staging/development cannot enable a
  fault provider; only `Testing`/`Demo` can; disabled provider cannot arm;
  constructor surface is explicit `(environment, enabled)` with default `false`.
- `scripts/security/check-w14-release-privacy.py` — no production source
  constructs an enabled provider; Payment and Gateway `/dev/` routes are behind
  `IsDevelopment()`; Android release source sets contain no debug/fault harness
  references.

Not proven: a deployed release environment's IAM/network boundary. The code gate
is necessary but not a substitute for deployment controls.

## M04 — Optional P1

Not attempted. The W14 gates are not all green: no Docker runtime result exists
on this host; Firebase/device proof and A/D review remain external.
