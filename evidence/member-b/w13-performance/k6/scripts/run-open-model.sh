#!/usr/bin/env bash
# B-W13-02/03/04: reproducible open-model run against the real Driver host.
# Run from Git Bash on the Windows host. Isolated Docker network, disposable
# PostgreSQL, real Driver image built from this commit, k6 constant-arrival-rate.
set -euo pipefail
# Git Bash must not rewrite container-internal paths (/scripts, /results).
export MSYS_NO_PATHCONV=1

K6_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -W)"
SCRIPTS="$K6_DIR/scripts"
RESULTS="${RESULTS_DIR:-$K6_DIR/raw-results}"
IMAGE="${IMAGE:-b-w13-driver:3f39fac}"
NET="${NET:-b-w13-perf}"
PG="${PG:-b-w13-perf-pg}"
DRIVER="${DRIVER:-b-w13-perf-driver}"
REDIS="${REDIS:-b-w13-perf-redis}"
PG_PASSWORD="perf-local-only"
SIGNING_KEY="perf-local-signing-key-32-bytes-minimum"
ISSUER="perf-local"
AUDIENCE="perf-local"
DRIVER_PORT="${DRIVER_PORT:-58082}"
DRIVER_COUNT=5000
RATES="${RATES:-10 25 50 100}"
DURATION="${DURATION:-30s}"
WARMUP_DURATION="${WARMUP_DURATION:-10s}"
KEEP="${KEEP:-0}"

mkdir -p "$RESULTS"
if command -v cygpath >/dev/null 2>&1; then RESULTS_WIN="$(cygpath -m "$RESULTS")"; else RESULTS_WIN="$RESULTS"; fi
SAMPLER=""

cleanup() {
  stop_sampler
  if [ "$KEEP" = "1" ]; then
    echo "KEEP=1: leaving $PG and $DRIVER running"
    return
  fi
  docker rm -f "$DRIVER" "$PG" "$REDIS" >/dev/null 2>&1 || true
  docker network rm "$NET" >/dev/null 2>&1 || true
}
trap cleanup EXIT

stop_sampler() {
  if [ -n "$SAMPLER" ]; then
    kill "$SAMPLER" 2>/dev/null || true
    wait "$SAMPLER" 2>/dev/null || true
    SAMPLER=""
  fi
}

start_sampler() {
  local tag="$1"
  : > "$RESULTS/resources-$tag.csv"
  : > "$RESULTS/db-connections-$tag.csv"
  (
    while true; do
      docker stats --no-stream --format '{{.Name}},{{.CPUPerc}},{{.MemUsage}}' "$DRIVER" "$PG" \
        >> "$RESULTS/resources-$tag.csv" 2>/dev/null || true
      docker exec "$PG" psql -U driver_app -d driver_db -t -A \
        -c "SELECT count(*) FROM pg_stat_activity WHERE datname='driver_db'" \
        >> "$RESULTS/db-connections-$tag.csv" 2>/dev/null || true
      sleep 1
    done
  ) &
  SAMPLER=$!
}

psql_value() {
  docker exec "$PG" psql -U driver_app -d driver_db -t -A -c "$1" | tr -d '[:space:]'
}

seed() {
  local prefix="$1" count="$2"
  docker exec -i "$PG" psql -U driver_app -d driver_db -v ON_ERROR_STOP=1 -q -c "
    INSERT INTO drivers (driver_id, status, version, created_at, updated_at, session_epoch)
    SELECT '${prefix}-' || lpad(i::text, 6, '0'), 'AVAILABLE', 0, now(), now(), 0
    FROM generate_series(1, ${count}) AS i;"
}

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

measure_invariants() {
  local prefix="$1" tag="$2"
  local reserved history active_history duplicates decisions reserved_k6 iterations
  reserved=$(psql_value "SELECT count(*) FROM drivers WHERE driver_id LIKE '${prefix}-%' AND status='RESERVED'")
  history=$(psql_value "SELECT count(*) FROM driver_reservation_history WHERE driver_id LIKE '${prefix}-%'")
  active_history=$(psql_value "SELECT count(*) FROM driver_reservation_history WHERE driver_id LIKE '${prefix}-%' AND released_at IS NULL AND completed_at IS NULL")
  duplicates=$(psql_value "SELECT count(*) FROM (SELECT reserved_trip_id FROM drivers WHERE driver_id LIKE '${prefix}-%' AND status='RESERVED' GROUP BY reserved_trip_id HAVING count(*)>1) x")
  decisions=$(psql_value "SELECT count(*) FROM driver_reservation_decisions WHERE driver_id LIKE '${prefix}-%'")
  reserved_k6=$(python -c "import json;d=json.load(open(r'$RESULTS_WIN/summary-$tag.json'));print(int(d['metrics'].get('reserved_success',{}).get('count',0)))" 2>/dev/null || echo 0)
  iterations=$(python -c "import json;d=json.load(open(r'$RESULTS_WIN/summary-$tag.json'));print(int(d['metrics'].get('iterations',{}).get('count',0)))" 2>/dev/null || echo 0)
  cat > "$RESULTS/invariants-$tag.txt" <<EOF
tag=$tag
prefix=$prefix
k6_iterations=$iterations
k6_reserved_success=$reserved_k6
db_reserved_rows=$reserved
db_history_rows=$history
db_active_history_rows=$active_history
db_duplicate_active_trip_rows=$duplicates
db_negative_decisions=$decisions
reserved_matches_k6=$([ "$reserved" = "$reserved_k6" ] && echo yes || echo no)
history_matches_reserved=$([ "$history" = "$reserved" ] && echo yes || echo no)
duplicates_zero=$([ "$duplicates" = "0" ] && echo yes || echo no)
decisions_zero=$([ "$decisions" = "0" ] && echo yes || echo no)
EOF
}

docker image inspect "$IMAGE" >/dev/null 2>&1 || {
  echo "Missing $IMAGE. Build it with: docker build -f backend/Dockerfile --build-arg PROJECT_PATH=src/Services/Driver --build-arg ASSEMBLY_NAME=Driver -t $IMAGE ."
  exit 1
}
docker image inspect grafana/k6:0.54.0 >/dev/null 2>&1 || {
  echo "Missing grafana/k6:0.54.0 image"
  exit 1
}

docker network inspect "$NET" >/dev/null 2>&1 || docker network create "$NET" >/dev/null
docker rm -f "$DRIVER" "$PG" "$REDIS" >/dev/null 2>&1 || true
docker run -d --name "$PG" --network "$NET" \
  -e POSTGRES_USER=driver_app -e POSTGRES_PASSWORD="$PG_PASSWORD" -e POSTGRES_DB=driver_db \
  postgres:18.6 >/dev/null
docker run -d --name "$REDIS" --network "$NET" redis:8.10.2 >/dev/null
for _ in $(seq 1 60); do
  docker exec "$PG" pg_isready -U driver_app -d driver_db >/dev/null 2>&1 && break
  sleep 1
done
docker run -d --name "$DRIVER" --network "$NET" -p "127.0.0.1:${DRIVER_PORT}:8080" \
  -e ASPNETCORE_ENVIRONMENT=Development \
  -e "ConnectionStrings__DriverDatabase=Host=$PG;Database=driver_db;Username=driver_app;Password=$PG_PASSWORD" \
  -e "Authentication__Issuer=$ISSUER" \
  -e "Authentication__Audience=$AUDIENCE" \
  -e "Authentication__SigningKey=$SIGNING_KEY" \
  -e MatchingReservation__Enabled=true \
  -e ServiceIdentity__MatchingServiceSubject=matching-svc \
  -e DatabaseMigrate__OnStartup=true \
  -e "REDIS_HOST=$REDIS" \
  "$IMAGE" >/dev/null
ready=""
for _ in $(seq 1 90); do
  code=$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:${DRIVER_PORT}/health/ready" || true)
  if [ "$code" = "200" ]; then ready=200; break; fi
  sleep 1
done
if [ "$ready" != "200" ]; then
  echo "Driver did not become ready"
  docker logs "$DRIVER" | tail -80
  exit 1
fi

TOKEN=$(python - <<PY
import base64, hashlib, hmac, json, time
def b64(value):
    return base64.urlsafe_b64encode(value).rstrip(b'=')
header = b64(json.dumps({"alg":"HS256","typ":"JWT"}, separators=(',',':')).encode())
payload = b64(json.dumps({
    "iss": "$ISSUER",
    "aud": "$AUDIENCE",
    "sub": "matching-svc",
    "role": "MatchingService",
    "exp": int(time.time()) + 7200
}, separators=(',',':')).encode())
signature = b64(hmac.new(b"$SIGNING_KEY", header + b'.' + payload, hashlib.sha256).digest())
print((header + b'.' + payload + b'.' + signature).decode())
PY
)

seed perf-driver-warmup 1000
run_k6 10 "$WARMUP_DURATION" perf-driver-warmup warmup 0

offset=1000000
for rate in $RATES; do
  prefix="perf-driver-r${rate}"
  seed "$prefix" "$DRIVER_COUNT"
  start_sampler "r${rate}"
  run_k6 "$rate" "$DURATION" "$prefix" "r${rate}" "$offset"
  stop_sampler
  offset=$((offset + 1000000))
  measure_invariants "$prefix" "r${rate}"
done

python - <<PY
import json, pathlib
results = pathlib.Path(r"$RESULTS")
summary = {"rates": [], "image": "$IMAGE", "duration": "$DURATION",
           "driverCountPerRate": $DRIVER_COUNT, "openModel": "constant-arrival-rate"}
for rate in [int(x) for x in "$RATES".split()]:
    path = results / f"summary-r{rate}.json"
    if not path.exists():
        summary["rates"].append({"offered_rate": rate, "status": "NO_SUMMARY"})
        continue
    data = json.loads(path.read_text())
    metrics = data.get("metrics", {})
    def metric(name, key="count"):
        value = metrics.get(name, {})
        return value.get(key)
    summary["rates"].append({
        "offered_rate": rate,
        "achieved_http_rate": metric("http_reqs", "rate"),
        "iterations": metric("iterations"),
        "dropped_iterations": metric("dropped_iterations"),
        "http_req_failed_rate": metric("http_req_failed", "rate"),
        "reserved_success": metric("reserved_success"),
        "business_conflicts": metric("business_conflicts"),
        "validation_failures": metric("validation_failures"),
        "p50_ms": metric("http_req_duration", "p(50)"),
        "p95_ms": metric("http_req_duration", "p(95)"),
        "p99_ms": metric("http_req_duration", "p(99)"),
        "max_ms": metric("http_req_duration", "max"),
    })
(results / "summary.json").write_text(json.dumps(summary, indent=2) + "\n")
print(json.dumps(summary, indent=2))
PY

p95_50=$(python -c "import json;d=json.load(open(r'$RESULTS_WIN/summary-r50.json'));print(int(d['metrics']['http_req_duration']['p(95)']+0.999))" 2>/dev/null || echo 0)
threshold=$((p95_50 * 3 / 2))
cat > "$RESULTS/thresholds.json" <<EOF
{
  "note": "Thresholds are derived after the baseline, not invented before it.",
  "baseline_50_rps_p95_ms": $p95_50,
  "confirmation_50_rps_p95_threshold_ms": $threshold,
  "correctness_threshold": "checks rate > 0.99 and zero invariant violations after load"
}
EOF
seed perf-driver-r50-confirm 5000
run_k6 50 "$DURATION" perf-driver-r50-confirm r50-confirm 9000000 "$threshold"
measure_invariants perf-driver-r50-confirm r50-confirm

echo "Results: $RESULTS"
