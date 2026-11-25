# PIN duplicate-submit, re-arm and privacy proof (F-03 §18)

## Cross-path duplicate fence

`PickupPinEntryTest.buttonThenImeDoneInSameChallengeDispatchesOnce` (connected):

- types a valid synthetic PIN into the real component,
- taps the submit button, then triggers IME Done with the same composition/session/challenge,
- asserts exactly one `onSubmit` value.

Existing tests continue to cover repeated taps and editing re-arm; the component's guard is `dispatchedPin` keyed by `(resetKey, enabled)`.

## Legitimate retry after resolved rejection

`PickupPinEntryTest.clearAllowsSamePinRetryAfterResolvedRejection`:

- submits once via IME Done,
- presses Clear (which now also clears `dispatchedPin`),
- retypes the same PIN and submits via the button,
- asserts exactly two submissions `[PIN, PIN]`.

`PickupPinEntry.kt` change: the clear action resets both `pin` and `dispatchedPin`. A repeated tap without editing or clearing still cannot double-dispatch; the component re-arms on clear/change/key change and documents this in-source.

## Persistence and privacy (device, `emulator-5560`, API 36)

`android/scripts/pickup-pin-persistence-proof.py` (receipt `platform/pin-persistence/proof.json`):

| Stage | Observed |
|---|---|
| Typed | synthetic `482915` → progress `6 of 6 digits entered`; IME Done dispatched one submit |
| Logcat | `submit observed (value not logged)`; PIN absent |
| App-private storage (`run-as find`/`cat` over every file) | PIN absent (`[]`) |
| Process death | `am force-stop`, transport-confirmed absence |
| Relaunch | new PID; progress `0 of 6 digits entered`; no submit replay; PIN absent from logcat |
| Scanner positive control | controlled artifact in `/data/local/tmp` containing `482915` detected (`grep -c` = 1), then removed |

The positive control proves the detection method would catch the synthetic value if it leaked; no PIN logging exists in production code. Attempt history: `platform/pin-persistence-attempt1` retained (only the positive-control shell quoting failed; primary stages had passed).

## Limitations

- No authenticated server `VerifyPickupPin` exists (A dependency); the submit callback is presentation-only and is not reported as a server verification.
- Server-side PIN privacy (challenge storage, comparison, rate limiting) remains A/C-owned.
