# Final v1.1.0 connected confirmation

| Item | Value |
| --- | --- |
| Branch | `leader/integration-v1.1` |
| HEAD | `e9a0d7a757479a17736a7844ea14657b25cd31d3` |
| Tree | `cf2de82584d373b4a367a437b33dde1a3fa9f637` |
| Worktree during runs | clean (both receipts record `dirty: false`) |
| Device | `emulator-5554`, API 36 / Android 16, 1080x1920 @ 420 dpi, navigation_mode 2 |

| Suite | Receipt | Started | Passed | Failed | Errors | Skipped |
| --- | --- | --- | --- | --- | --- | --- |
| `:presentation:connectedDebugAndroidTest` | `20261126T120823Z-4c1b92b2` | 197 | 197 | 0 | 0 | 0 |
| `:app:connectedDebugAndroidTest` | `20261126T121330Z-99170fd4` | 6 | 6 | 0 | 0 | 0 |

The emulator was rebooted before these runs to clear a `System UI isn't
responding` state that invalidated an earlier re-run (injected back gestures
and IME focus never reached the app). Gesture navigation mode 2, rotation lock
0 and disabled animations were confirmed after boot.

Files:

- `presentation-receipt-summary.json` / `app-receipt-summary.json` - run IDs,
  source head/tree/dirty, device observations, XML hashes and counts.
  Raw receipts and logcat remain under `android/build/test-receipts/`
  (gitignored).
- `presentation-results.xml` / `app-results.xml` - JUnit result XMLs.
