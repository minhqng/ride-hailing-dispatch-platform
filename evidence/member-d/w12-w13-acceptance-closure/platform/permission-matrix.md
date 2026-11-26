# Android permission matrix (D-W14-10)

## Environment

```text
Device: W14_REVIEW (sdk_gphone64_x86_64), API 36
Profile: 1920x720 px at density 320 = 960x360 dp, gesture navigation
Harness: debug-only DriverPlatformHarnessActivity
Transitions: adb `pm grant`/`pm revoke`, `settings put secure location_mode`
```

These are real OS permission states, not mock results. They are applied via adb,
not by tapping the system prompt; the "denied/permanently denied" user-prompt
languages remain distinct (see limitations). Raw JSON/screenshots:
`platform/raw/permission-fgs/`.

## Observed cases

| Case | OS permissions (FINE/COARSE/NOTIF) | Presentation | Location mode | FGS | Result |
|---|---|---|---|---|---|
| No permission | false/false/false | `Status: NotDetermined`, "user can be prompted directly" | 3 | absent | PASS |
| Approximate only | false/true/false | `Status: Granted`, `Precision: APPROXIMATE` | 3 | absent | PASS |
| Precise | true/true/false | `Status: Granted`, `Precision: PRECISE` | 3 | absent | PASS |
| Denied/revoked | false/false/false | `Status: NotDetermined` (same promptable presentation) | 3 | absent | PASS |
| Location services off | false/false/false | `Status: Disabled` (section 3) | 0 | absent | PASS |
| Revoked while FGS active | false/false/true | app process killed by OS; UI gone | 3 | absent | PASS |
| Grant while backgrounded, return | true/true/true | `Status: Granted`, `Precision: PRECISE` on resume | 3 | absent | PASS |

Privacy/permission scope: the app requests foreground COARSE/FINE,
FOREGROUND_SERVICE_LOCATION and POST_NOTIFICATIONS only; no background
location permission was requested or granted.

## What this proves / does not prove

- Proves OS state → app presentation mapping for no/approx/precise/denied,
  services-off, revoke-while-active and resume-refresh.
- Proves no service record exists without a legal foreground start.
- Does **not** prove the "permanently denied / don't ask again" UI flow: it was
  not driven through the system prompt (`NOT_RUN`).
- Does **not** prove session switch/logout during pending upload
  (`NOT_RUN`, no authenticated session).
- Backend Driver availability was not consulted; availability vs permission is
  still separate.

Restored after execution: `pm clear`, permissions revoked, location mode 3,
Gboard reselected. No background location permission was added.
