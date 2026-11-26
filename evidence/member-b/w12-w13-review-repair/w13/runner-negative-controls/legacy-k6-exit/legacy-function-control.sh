#!/usr/bin/env bash
set -euo pipefail
export MSYS_NO_PATHCONV=1
SCRIPTS='D:/ride-hailing-b-w12-w13-repair/evidence/member-b/w13-performance/k6/scripts'
RESULTS='D:/ride-hailing-b-w12-w13-repair/evidence/member-b/w12-w13-review-repair/w13/runner-negative-controls/legacy-k6-exit'
NET=b-repair-legacy-control
DRIVER=127.0.0.1
TOKEN=test-placeholder
DRIVER_COUNT=1
OWNED_NET=$(docker network create "$NET")
trap 'docker network rm "$OWNED_NET" >/dev/null' EXIT
run_k6() {
  local rate="$1" duration="$2" prefix="$3" tag="$4" offset="$5" p95="${6:-}"
  set +e
  docker run --rm --network "$NET" \
    -v "$SCRIPTS:/scripts:ro" \
    -v "$RESULTS:/results" \
    -e BASE_URL="http://$DRIVER:8080" \
    -e TOKEN="$TOKEN" \
    -e RATE="$rate" \
    -e DURATION="$duration" \
    -e DRIVER_PREFIX="$prefix" \
    -e DRIVER_COUNT="$DRIVER_COUNT" \
    -e RUN_OFFSET="$offset" \
    ${p95:+-e P95_MS="$p95"} \
    grafana/k6:0.54.0 run --summary-export "/results/summary-$tag.json" \
    /scripts/reserve-open-model.js > "$RESULTS/k6-$tag.log" 2>&1
  local code=$?
  set -e
  echo "$code" > "$RESULTS/k6-$tag.exit"
  echo "k6 $tag exit=$code"
}

run_k6 1 1s legacy legacy 0
function_exit=$?
actual=$(cat "$RESULTS/k6-legacy.exit")
printf '{"legacyFunctionExit":%s,"actualK6Exit":%s}\n' "$function_exit" "$actual" > "$RESULTS/reproduction.json"
[ "$function_exit" = 0 ] && [ "$actual" != 0 ]
