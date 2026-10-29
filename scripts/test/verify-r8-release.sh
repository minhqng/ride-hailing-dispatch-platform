#!/usr/bin/env bash
# Local R8 release gate. GitHub Actions is billing-blocked for this repository,
# so the same proof is executed here on the build host and retained as evidence.
# This gate builds and verifies the artifact only; it does not sign, publish or
# upload the APK/mapping. Signing and distribution remain W15 scope.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$root/android"

# Fail with an actionable message instead of silently using a host-specific
# JDK/SDK. The CI workflow sets both through setup-java/setup-android.
: "${JAVA_HOME:?JAVA_HOME must point to a JDK 17+ installation}"
: "${ANDROID_HOME:?ANDROID_HOME must point to the Android SDK}"
export PATH="$JAVA_HOME/bin:$PATH"
export PATH="$ANDROID_HOME/platform-tools:$PATH"

log="${R8_GATE_LOG:-$root/android/build/r8-local-gate.log}"
mkdir -p "$(dirname "$log")"
printf 'R8 local gate invocation: %s\n' "$0 $*" | tee "$log"

echo "== 1/4 optimized release build =="
set -o pipefail
./gradlew :app:assembleRelease --rerun-tasks --no-build-cache --no-daemon \
  --console=plain 2>&1 | tee -a "$log"
grep -Fxq '> Task :app:minifyReleaseWithR8' "$log"

echo "== 2/4 release artifact verification =="
# Resolve the declared release output instead of assuming one file name.
shopt -s nullglob
apks=(app/build/outputs/apk/release/*.apk)
shopt -u nullglob
if [ "${#apks[@]}" -ne 1 ]; then
  echo "expected exactly one release APK, found ${#apks[@]}" >&2
  exit 1
fi
apk="${apks[0]}"
mapping=app/build/outputs/mapping/release/mapping.txt
seeds=app/build/outputs/mapping/release/seeds.txt
configuration=app/build/outputs/mapping/release/configuration.txt
usage=app/build/outputs/mapping/release/usage.txt
test -s "$apk"
test -s "$mapping"
test -s "$seeds"
test -s "$configuration"
test -s "$usage"
[ "$(head -1 "$mapping")" = "# compiler: R8" ]
grep -q "dev.ridehailing.mobile.MainActivity" "$seeds"
# ProGuard optimize configuration is applied and was not disabled.
grep -q "proguard-android-optimize.txt" "$configuration"
if grep -q -- "-dontoptimize" "$configuration"; then
  echo "R8 optimization was disabled by -dontoptimize" >&2
  exit 1
fi
# Shrinking actually removed application classes and resources stayed packaged.
grep -q '^dev\.ridehailing\.' "$usage"
# Read the whole listing so grep never closes the pipe early (SIGPIPE/141).
entries="$(unzip -Z1 "$apk")"
grep -qx "classes.dex" <<<"$entries"
grep -qx "resources.arsc" <<<"$entries"
if grep -q "android.enableR8.fullMode=false" gradle.properties; then
  echo "R8 full-mode opt-out found in gradle.properties" >&2
  exit 1
fi
echo "APK: $(stat -c%s "$apk") bytes; mapping: $(stat -c%s "$mapping") bytes"

echo "== 3/4 debug build and JVM tests =="
# Root testDebugUnitTest covers app, data and presentation; :domain is pure JVM.
./gradlew :app:assembleDebug testDebugUnitTest --rerun-tasks --no-build-cache \
  --no-daemon --console=plain 2>&1 | tee -a "$log"
./gradlew :domain:test --rerun-tasks --no-build-cache --no-daemon --console=plain \
  2>&1 | tee -a "$log"

echo "== 4/4 lint =="
./gradlew lint --rerun-tasks --no-build-cache --no-daemon --console=plain \
  2>&1 | tee -a "$log"

echo "LOCAL_R8_RELEASE_GATE: PASS"
echo "LOG: $log"
echo "RUNTIME_SMOKE: separate device proof required; unsigned APK is not installed by this gate."
