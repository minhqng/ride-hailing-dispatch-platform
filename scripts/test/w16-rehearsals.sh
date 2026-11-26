#!/usr/bin/env bash
# B-W16-01..06: independent contention and UNKNOWN rehearsals on the local
# frozen checkpoint. Each invocation starts its own PostgreSQL/broker
# containers; no state is reused between rehearsals.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
OUT="${W16_EVIDENCE_DIR:-$REPO_ROOT/evidence/member-b/w16-final/raw/rehearsals}"
mkdir -p "$OUT"
export TESTCONTAINERS_RYUK_DISABLED=true

run_contention() {
  local run="$1"
  local dir="$OUT/contention/run$run"
  mkdir -p "$dir"
  W13_EVIDENCE_DIR="$dir" dotnet test \
    "$REPO_ROOT/backend/tests/Driver.Tests/Driver.Tests.csproj" -c Release \
    --filter "FullyQualifiedName~E01_ContentionCurve_ExactlyOneWinner_AtEveryLevel" \
    --logger "console;verbosity=normal" \
    --logger "trx;LogFileName=contention-run$run.trx" \
    --results-directory "$dir" > "$dir/console.log" 2>&1
  echo "contention run$run exit=$?"
}

run_unknown() {
  local run="$1"
  local dir="$OUT/unknown/run$run"
  mkdir -p "$dir"
  dotnet test \
    "$REPO_ROOT/backend/tests/DriverMatching.Integration/DriverMatching.Integration.csproj" -c Release \
    --filter "FullyQualifiedName~CommitThenLostResponse_DurableR1BlocksD2_AndSameR1Reconciles" \
    --logger "console;verbosity=normal" \
    --logger "trx;LogFileName=unknown-run$run.trx" \
    --results-directory "$dir" > "$dir/console.log" 2>&1
  echo "unknown run$run exit=$?"
}

for run in 1 2 3; do run_contention "$run"; done
for run in 1 2 3; do run_unknown "$run"; done
