#!/usr/bin/env bash
# Local R8 release gate. GitHub Actions is billing-blocked for this repository,
# so the same proof is executed here on the build host and retained as evidence.
# This gate builds and verifies the artifact only; it does not sign, publish or
# upload the APK/mapping. Signing and distribution remain W15 scope.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$root/android"

: "${JAVA_HOME:=/opt/android-studio/jbr}"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
: "${ANDROID_HOME:=/home/minhqng/Android/Sdk}"
export ANDROID_HOME
export PATH="$ANDROID_HOME/platform-tools:$PATH"

log="${R8_GATE_LOG:-$root/android/build/r8-local-gate.log}"
mkdir -p "$(dirname "$log")"

echo "== 1/4 optimized release build =="
./gradlew :app:assembleRelease --rerun-tasks --no-build-cache --no-daemon \
  --console=plain 2>&1 | tee "$log"
grep -Fxq '> Task :app:minifyReleaseWithR8' "$log"

echo "== 2/4 release artifact verification =="
apk=app/build/outputs/apk/release/app-release-unsigned.apk
mapping=app/build/outputs/mapping/release/mapping.txt
seeds=app/build/outputs/mapping/release/seeds.txt
test -s "$apk"
test -s "$mapping"
test -s "$seeds"
[ "$(head -1 "$mapping")" = "# compiler: R8" ]
grep -q "dev.ridehailing.mobile.MainActivity" "$seeds"
unzip -l "$apk" | grep -q "classes.dex"
unzip -l "$apk" | grep -q "resources.arsc"
if grep -q "android.enableR8.fullMode=false" gradle.properties; then
  echo "R8 full-mode opt-out found in gradle.properties" >&2
  exit 1
fi
echo "APK: $(stat -c%s "$apk") bytes; mapping: $(stat -c%s "$mapping") bytes"

echo "== 3/4 debug build and JVM tests =="
./gradlew :app:assembleDebug testDebugUnitTest --rerun-tasks --no-build-cache \
  --no-daemon --console=plain
./gradlew :domain:test --rerun-tasks --no-build-cache --no-daemon --console=plain

echo "== 4/4 lint =="
./gradlew lint --no-daemon --console=plain

echo "LOCAL_R8_RELEASE_GATE: PASS"
echo "RUNTIME_SMOKE: separate device proof required; unsigned APK is not installed by this gate."
