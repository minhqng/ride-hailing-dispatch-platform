# Optimized release runtime status

R8_BUILD = PASS. R8_STARTUP = PASS. R8_FULL_RUNTIME = PARTIAL.
Issue [#98](https://github.com/minhqng/ride-hailing-dispatch-platform/issues/98)
remains OPEN and was not modified.

The final source candidate `7906c7030d779864535f723bdf199c3b416b5ef9` builds
with the existing AGP optimization DSL enabled. No broad keep rule, missing-class
suppression, optimization disablement or production signing material was added.
The unsigned release was signed locally with the existing Android debug key for
this test only. The signed APK verifies v2/v3 and was installed on the task-owned
API36 emulator. After force-stop, `am start -W` reported COLD / Status ok,
TotalTime 1383ms; PID4422 remained alive through screenshot/hierarchy collection.
The actual Login screen was inspected. Package-scoped Logcat contains no observed
FATAL EXCEPTION/AndroidRuntime crash during this bounded observation. This is a
startup smoke, not a startup performance measurement.

The release manifest contains no debug Harness/Probe/TestActivity or Booking
recreation host. APK hashes and local paths are in evidence-manifest.json;
signature, launch, hierarchy, manifest and screenshot receipts are in artifacts/.
APKs and keys are not committed.

Authenticated role navigation, serialization against real services, Retrofit
requests, session recovery, notification/deeplink routing, Driver permission/FGS,
Offer/Trip and UNKNOWN/error paths were not exercised in the optimized APK.
Debug fixture and JVM coverage cannot satisfy those optimized runtime criteria.
Run the existing issue #98 acceptance checklist against an authorized test
backend/account pair and record each result before closing it. No production
credentials or signing configuration are required for this local review.
