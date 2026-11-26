#!/usr/bin/env bash
# Versioned repair runner. Disposable local infrastructure and real HTTP only.
set -euo pipefail
export MSYS_NO_PATHCONV=1
SCRIPTS="$(cd "$(dirname "${BASH_SOURCE[0]}")" && (pwd -W 2>/dev/null || pwd))"
RESULTS="${RESULTS_DIR:-$SCRIPTS/../k6-results/${RUN_ID:-repair-run1}}"
IMAGE="${IMAGE:-b-repair-driver:w12}"
NET="${NET:-b-repair-k6}"
PG="${PG:-b-repair-k6-pg}"
DRIVER="${DRIVER:-b-repair-k6-driver}"
REDIS="${REDIS:-b-repair-k6-redis}"
DRIVER_PORT="${DRIVER_PORT:-58092}"
RATES="${RATES:-10 25 50 100}"
DURATION="${DURATION:-30s}"
WARMUP_DURATION="${WARMUP_DURATION:-10s}"
DRIVER_COUNT=5000
OWNED_PG="" OWNED_DRIVER="" OWNED_REDIS="" OWNED_NET="" SAMPLER=""
export PG_PASSWORD="$(python -c 'import secrets; print(secrets.token_urlsafe(24))')"
export SIGNING_KEY="$(python -c 'import secrets; print(secrets.token_urlsafe(48))')"

stop_sampler() {
  if [ -n "$SAMPLER" ]; then kill "$SAMPLER" 2>/dev/null || true; wait "$SAMPLER" 2>/dev/null || true; SAMPLER=""; fi
}
cleanup() {
  stop_sampler
  for id in "$OWNED_DRIVER" "$OWNED_PG" "$OWNED_REDIS"; do
    if [ -n "$id" ]; then docker logs "$id" > "$RESULTS/container-$id.log" 2>&1 || true; fi
  done
  if [ -n "$OWNED_PG" ]; then
    docker exec "$OWNED_PG" psql -U driver_app -d driver_db -t -A -c \
      "SELECT 'current',count(*) FROM drivers WHERE status='RESERVED' UNION ALL SELECT 'history',count(*) FROM driver_reservation_history" \
      > "$RESULTS/final-database-counts.txt" 2>&1 || true
  fi
  for id in "$OWNED_DRIVER" "$OWNED_PG" "$OWNED_REDIS"; do [ -z "$id" ] || docker rm -f "$id" >/dev/null 2>&1 || true; done
  [ -z "$OWNED_NET" ] || docker network rm "$OWNED_NET" >/dev/null 2>&1 || true
}

if [ -d "$RESULTS" ] && [ -n "$(ls -A "$RESULTS")" ]; then echo 'Result directory is not empty' >&2; exit 2; fi
mkdir -p "$RESULTS"
RESULTS="$(cd "$RESULTS" && (pwd -W 2>/dev/null || pwd))"
trap 'runner_exit=$?; cleanup; exit "$runner_exit"' EXIT
for name in "$PG" "$DRIVER" "$REDIS"; do
  if docker container inspect "$name" >/dev/null 2>&1; then echo "Existing resource: $name" >&2; exit 2; fi
done
for rate in $RATES; do [[ "$rate" =~ ^[1-9][0-9]*$ ]] || { echo 'Invalid offered rate' >&2; exit 2; }; done
docker image inspect "$IMAGE" >/dev/null
OWNED_NET=$(docker network create "$NET")
OWNED_PG=$(docker create --name "$PG" --network "$NET" -e POSTGRES_USER=driver_app \
  -e POSTGRES_PASSWORD="$PG_PASSWORD" -e POSTGRES_DB=driver_db postgres:18.6)
docker start "$OWNED_PG" >/dev/null
OWNED_REDIS=$(docker create --name "$REDIS" --network "$NET" redis:8.10.2)
docker start "$OWNED_REDIS" >/dev/null
for _ in $(seq 1 60); do docker exec "$OWNED_PG" pg_isready -U driver_app -d driver_db >/dev/null 2>&1 && break; sleep 1; done
OWNED_DRIVER=$(docker create --name "$DRIVER" --network "$NET" -p "127.0.0.1:$DRIVER_PORT:8080" \
  -e ASPNETCORE_ENVIRONMENT=Development \
  -e "ConnectionStrings__DriverDatabase=Host=$PG;Database=driver_db;Username=driver_app;Password=$PG_PASSWORD" \
  -e Authentication__Issuer=perf-local -e Authentication__Audience=perf-local \
  -e Authentication__SigningKey="$SIGNING_KEY" -e MatchingReservation__Enabled=true \
  -e ServiceIdentity__MatchingServiceSubject=matching-svc -e DatabaseMigrate__OnStartup=true \
  -e REDIS_HOST="$REDIS" "$IMAGE")
docker start "$OWNED_DRIVER" >/dev/null
ready=""
for _ in $(seq 1 90); do
  if [ "$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$DRIVER_PORT/health/ready" || true)" = 200 ]; then ready=1; break; fi
  sleep 1
done
[ -n "$ready" ] || { echo 'Driver readiness failed' >&2; exit 2; }
TOKEN=$(python - <<'PY'
import base64,hashlib,hmac,json,os,time
def b64(b): return base64.urlsafe_b64encode(b).rstrip(b'=')
h=b64(b'{"alg":"HS256","typ":"JWT"}')
p=b64(json.dumps({'iss':'perf-local','aud':'perf-local','sub':'matching-svc','role':'MatchingService','exp':int(time.time())+3600}).encode())
s=b64(hmac.new(os.environ['SIGNING_KEY'].encode(),h+b'.'+p,hashlib.sha256).digest())
print((h+b'.'+p+b'.'+s).decode())
PY
)
docker exec "$OWNED_PG" psql -U driver_app -d driver_db -t -A -c 'SELECT version()' > "$RESULTS/postgres-version.txt"
docker exec "$OWNED_REDIS" redis-server --version > "$RESULTS/redis-version.txt"
docker image inspect "$IMAGE" --format '{{.Id}}' > "$RESULTS/service-image-id.txt"

seconds() { python - "$1" <<'PY'
import re,sys
m=re.fullmatch(r'(\d+(?:\.\d+)?)(ms|s|m|h)',sys.argv[1])
if not m: raise SystemExit('Unsupported duration')
print(float(m[1])*{'ms':.001,'s':1,'m':60,'h':3600}[m[2]])
PY
}
psql_value() { docker exec "$OWNED_PG" psql -U driver_app -d driver_db -t -A -v ON_ERROR_STOP=1 -c "$1" | tr -d '[:space:]'; }
seed() {
  docker exec "$OWNED_PG" psql -U driver_app -d driver_db -v ON_ERROR_STOP=1 -q -c \
    "INSERT INTO drivers(driver_id,status,version,created_at,updated_at,session_epoch) SELECT '$1-' || lpad(i::text,6,'0'),'AVAILABLE',0,now(),now(),0 FROM generate_series(1,$DRIVER_COUNT) i"
}
run_k6() {
  local rate="$1" duration="$2" prefix="$3" tag="$4" offset="$5" p95="${6:-}" code
  local extra=()
  [ -z "$p95" ] || extra=(-e "P95_MS=$p95")
  if docker run --rm --network "$NET" -v "$SCRIPTS:/scripts:ro" -v "$RESULTS:/results" \
      -e BASE_URL="http://$DRIVER:8080" -e TOKEN="$TOKEN" -e RATE="$rate" -e DURATION="$duration" \
      -e DRIVER_PREFIX="$prefix" -e DRIVER_COUNT="$DRIVER_COUNT" -e RUN_OFFSET="$offset" "${extra[@]}" \
      grafana/k6:0.54.0 run --summary-export "/results/summary-$tag.json" /scripts/reserve-open-model.js \
      > "$RESULTS/k6-$tag.log" 2>&1; then code=0; else code=$?; fi
  echo "$code" > "$RESULTS/k6-$tag.exit"
  echo "k6 $tag exit=$code"
  return "$code"
}
audit() {
  local prefix="$1" tag="$2" rate="$3" duration="$4" p95="${5:-}"
  local reserved history active duplicates decisions extra=()
  reserved=$(psql_value "SELECT count(*) FROM drivers WHERE driver_id LIKE '$prefix-%' AND status='RESERVED'")
  history=$(psql_value "SELECT count(*) FROM driver_reservation_history WHERE driver_id LIKE '$prefix-%'")
  active=$(psql_value "SELECT count(*) FROM driver_reservation_history WHERE driver_id LIKE '$prefix-%' AND released_at IS NULL AND completed_at IS NULL")
  duplicates=$(psql_value "SELECT (SELECT count(*) FROM (SELECT reserved_trip_id FROM drivers WHERE driver_id LIKE '$prefix-%' AND status='RESERVED' GROUP BY reserved_trip_id HAVING count(*)>1) t)+(SELECT count(*) FROM (SELECT driver_id FROM driver_reservation_history WHERE driver_id LIKE '$prefix-%' AND released_at IS NULL AND completed_at IS NULL GROUP BY driver_id HAVING count(*)>1) h)")
  decisions=$(psql_value "SELECT count(*) FROM driver_reservation_decisions WHERE driver_id LIKE '$prefix-%'")
  python - "$RESULTS/db-$tag.json" "$reserved" "$history" "$active" "$duplicates" "$decisions" <<'PY'
import json,pathlib,sys
pathlib.Path(sys.argv[1]).write_text(json.dumps(dict(zip(['reserved','history','active_history','duplicates','decisions'],map(int,sys.argv[2:]))),indent=2)+'\n')
PY
  [ -z "$p95" ] || extra=(--p95-ms "$p95")
  python "$SCRIPTS/benchmark-gates.py" k6 "$RESULTS/summary-$tag.json" --db "$RESULTS/db-$tag.json" \
    --exit-status "$(cat "$RESULTS/k6-$tag.exit")" --rate "$rate" --seconds "$(seconds "$duration")" \
    --output "$RESULTS/audit-$tag.json" "${extra[@]}"
}
start_sampler() {
  (while true; do
    docker stats --no-stream --format '{{.Name}},{{.CPUPerc}},{{.MemUsage}}' "$OWNED_DRIVER" "$OWNED_PG" >> "$RESULTS/resources-$1.csv" 2>/dev/null || true
    sleep 1
  done) &
  SAMPLER=$!
  echo "$SAMPLER" > "$RESULTS/sampler-$1.pid"
}

seed perf-warmup
run_k6 10 "$WARMUP_DURATION" perf-warmup warmup 0 "${P95_OVERRIDE:-}"
audit perf-warmup warmup 10 "$WARMUP_DURATION" "${P95_OVERRIDE:-}"
offset=1000000
for rate in $RATES; do
  seed "perf-r$rate"
  start_sampler "r$rate"
  run_k6 "$rate" "$DURATION" "perf-r$rate" "r$rate" "$offset" "${P95_OVERRIDE:-}"
  stop_sampler
  audit "perf-r$rate" "r$rate" "$rate" "$DURATION" "${P95_OVERRIDE:-}"
  offset=$((offset+1000000))
done
confirm_rate=50
if [[ " $RATES " != *" 50 "* ]]; then confirm_rate=${RATES%% *}; fi
threshold=$(python - "$RESULTS/summary-r$confirm_rate.json" <<'PY'
import json,math,sys
print(math.ceil(json.load(open(sys.argv[1]))['metrics']['http_req_duration']['p(95)']*1.5))
PY
)
printf '{"basis":"fresh baseline p95 times 1.5, rounded up; host-specific exploratory guard","rate":%s,"p95_limit_ms":%s}\n' "$confirm_rate" "$threshold" > "$RESULTS/thresholds.json"
seed perf-confirm
run_k6 "$confirm_rate" "$DURATION" perf-confirm confirmation 9000000 "$threshold"
audit perf-confirm confirmation "$confirm_rate" "$DURATION" "$threshold"
echo "Validated results: $RESULTS"
