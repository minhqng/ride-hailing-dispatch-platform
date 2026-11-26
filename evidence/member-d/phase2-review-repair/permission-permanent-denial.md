# Permission permanently-denied and Settings recovery (F-06 §23)

Environment: `emulator-5560`, API 36, production `DriverHomeScreen` hosted through the real `RideHailingNavHost` inside the debug recovery probe (fixture repositories; production permission launcher, rationale checks and Settings intent). Script: `android/scripts/permission-permanent-denial-proof.py`. Receipt: `platform/permission-permanent-denial/proof.json` + UI XML dumps and FGS dumps.

## Executed sequence and results

| Step | Interaction | Production UI | OS permission flags (fine) | FGS |
|---|---|---|---|---|
| Fresh (`pm clear`) | launch | `Not Requested` + `Grant Location Access` | `granted=false`, no `USER_SET` | absent |
| First denial | tap `Grant Location Access`; real OS dialog; tap `Don’t allow` | `Permission Denied` + `Grant Location Access` | `granted=false`, `USER_SET` | absent |
| Second denial | tap again; real OS dialog; tap `Don’t allow` | `Permanently Denied` + `Open App Settings` | `granted=false`, `USER_SET|USER_FIXED` | absent |
| Settings round-trip | tap `Open App Settings`; verify `com.android.settings/.spa.SpaActivity` on top; `KEYCODE_BACK` | app resumed; still `Permanently Denied` | unchanged | absent |
| Recovery | `pm grant` fine+coarse (ADB-seeded OS state, documented), HOME + bring task to front | `Precise Location Granted` | `granted=true` (`USER_FIXED` remains) | exactly one start, `isForeground=true`, `lastStartId=1` |

Business mutations during all denied stages: `start/complete/unable/online/offline = 0`; Accept dispatch counter `0`.

## Scope statement

- Initial denial, repeated denial, rationale → permanent denial, Settings action/return and grant recovery used **real taps through production code and the real OS dialog**.
- The final grant itself was **ADB-seeded** (`pm grant`) after a real Settings round-trip; this is not claimed as a human Settings toggle.
- No illegal tracking start occurred while denied; after the legal grant the production flow started exactly one foreground location service and did not issue any business mutation.

## Cleanup

App data cleared and process force-stopped at the end (`APP_DATA_CLEARED_AND_FORCE_STOPPED`); no ServiceRecord remained.
