#!/usr/bin/env bash
# Readiness/consumer check for the local integration overlay (including ordinary
# matching). It is not an end-to-end test and does not replace CI or a deployed
# production smoke check.
set -euo pipefail

cd "$(dirname "$0")/../.."

if [ -n "${COMPOSE_ENV_FILE:-}" ] && [ -f "${COMPOSE_ENV_FILE}" ]; then
  set -a
  # shellcheck disable=SC1090
  . "${COMPOSE_ENV_FILE}"
  set +a
elif [ -f .env ]; then
  set -a
  # shellcheck disable=SC1091
  . ./.env
  set +a
fi

: "${RABBITMQ_PASSWORD:?set in .env}"
RABBITMQ_USER="${RABBITMQ_USER:-ride}"
GATEWAY_PORT="${GATEWAY_PORT:-8080}"
TRIP_PORT="${TRIP_PORT:-8083}"
DRIVER_PORT="${DRIVER_PORT:-8082}"
MATCHING_PORT="${MATCHING_PORT:-8084}"
PAYMENT_PORT="${PAYMENT_PORT:-8085}"
INTEGRATION_PROJECT_NAME="ride-hailing-mobile-integration"
NORMAL_PROJECT_NAME="ride-hailing-mobile"
INTEGRATION_STRICT_ACCEPTANCE="${INTEGRATION_STRICT_ACCEPTANCE:-0}"

fail() { printf 'FAIL: %s\n' "$*" >&2; exit 1; }
say() { printf '%s\n' "$*"; }

# Fail closed on an ambiguous project identity before touching Docker. `-p`
# outranks COMPOSE_PROJECT_NAME, but an inherited override usually means the
# operator intended another stack; silently switching projects is how normal
# containers get recreated or removed.
if [ -n "${COMPOSE_PROJECT_NAME:-}" ] && [ "${COMPOSE_PROJECT_NAME}" != "${INTEGRATION_PROJECT_NAME}" ]; then
  fail "COMPOSE_PROJECT_NAME='${COMPOSE_PROJECT_NAME}' conflicts with the isolated integration project '${INTEGRATION_PROJECT_NAME}' (normal project: '${NORMAL_PROJECT_NAME}'). Unset it or set it to the integration project."
fi
COMPOSE=(docker compose -p "${INTEGRATION_PROJECT_NAME}")
if [ -n "${COMPOSE_ENV_FILE:-}" ]; then COMPOSE+=(--env-file "${COMPOSE_ENV_FILE}"); fi
COMPOSE+=(-f compose.yaml -f compose.integration.yaml)

configured_project="$("${COMPOSE[@]}" config --format json |
  python3 -c 'import json,sys; print(json.load(sys.stdin).get("name", ""))')"
[ "${configured_project}" = "${INTEGRATION_PROJECT_NAME}" ] ||
  fail "effective Compose project '${configured_project}' is not '${INTEGRATION_PROJECT_NAME}'"
[ "${configured_project}" != "${NORMAL_PROJECT_NAME}" ] ||
  fail "refusing to verify the normal local project '${NORMAL_PROJECT_NAME}'"
say "PROJECT ${configured_project} (normal project ${NORMAL_PROJECT_NAME} is out of scope)"

running_services="$("${COMPOSE[@]}" ps --status running --services)"
[ -n "${running_services}" ] || fail "no running containers in project '${INTEGRATION_PROJECT_NAME}'"
for expected in postgres redis rabbitmq trip payment driver matching gateway; do
  printf '%s\n' "${running_services}" | grep -qx "${expected}" ||
    fail "service '${expected}' is not running in project '${INTEGRATION_PROJECT_NAME}'"
done

health() {
  local url="$1" name="$2"
  curl --fail --silent --show-error --retry 30 --retry-delay 2 --retry-connrefused \
    --max-time 5 "$url" >/dev/null || fail "$name is not ready ($url)"
  say "READY  $name"
}

health "http://127.0.0.1:${GATEWAY_PORT}/health/ready" "gateway"
health "http://127.0.0.1:${TRIP_PORT}/health/ready" "trip (3 broker subscriptions)"
health "http://127.0.0.1:${DRIVER_PORT}/health/ready" "driver (DB + fact relay connected)"
health "http://127.0.0.1:${MATCHING_PORT}/health/ready" "matching (intake + terminal outbox connected)"
health "http://127.0.0.1:${PAYMENT_PORT}/health/ready" "payment (DB + messaging subscription)"

queue_consumers() {
  local queue="$1"
  curl --fail --silent --show-error -u "${RABBITMQ_USER}:${RABBITMQ_PASSWORD}" \
    "http://127.0.0.1:15672/api/queues/%2F/${queue}" |
    python3 -c 'import json,sys; print(json.load(sys.stdin).get("consumers", 0))'
}

# Authenticated edge probe: a short-lived Rider token must pass real JWT
# validation and Gateway→Trip routing; the same route without a token must fail.
if [ -n "${INTEGRATION_AUTH_SIGNING_KEY:-}" ]; then
  rider_token="$(python3 scripts/local-integration/mint-token.py --role Rider --subject smoke-rider --minutes 5)"
  authed_code="$(curl --silent --output /dev/null --write-out '%{http_code}'     -H "Authorization: Bearer ${rider_token}" "http://127.0.0.1:${GATEWAY_PORT}/rides/active")"
  case "$authed_code" in
    200|404) say "AUTHENTICATED_HTTP  Rider read accepted (${authed_code})" ;;
    *) fail "Authenticated Rider read returned ${authed_code}" ;;
  esac
  unauth_code="$(curl --silent --output /dev/null --write-out '%{http_code}'     "http://127.0.0.1:${GATEWAY_PORT}/rides/active")"
  [ "$unauth_code" = "401" ] || fail "Unauthenticated Rider read returned ${unauth_code}, expected 401"
  say "AUTHENTICATED_HTTP  unauthenticated read rejected (401)"

  service_token="$(python3 scripts/local-integration/mint-token.py --role TripService \
    --subject "${INTEGRATION_TRIP_SERVICE_SUBJECT:-trip-service}" --minutes 5)"
  service_code="$(curl --silent --output /dev/null --write-out '%{http_code}' \
    -H "Authorization: Bearer ${service_token}" \
    "http://127.0.0.1:${DRIVER_PORT}/internal/driver/smoke-driver/assignment")"
  case "$service_code" in
    200|404) say "SERVICE_AUTH  TripService→Driver accepted (${service_code})" ;;
    *) fail "Service-authenticated Driver assignment read returned ${service_code}" ;;
  esac
  service_unauth_code="$(curl --silent --output /dev/null --write-out '%{http_code}' \
    "http://127.0.0.1:${DRIVER_PORT}/internal/driver/smoke-driver/assignment")"
  [ "$service_unauth_code" = "401" ] || fail "Unauthenticated service read returned ${service_unauth_code}, expected 401"
  say "SERVICE_AUTH  unauthenticated service read rejected (401)"
else
  say "AUTHENTICATED_HTTP  NOT_RUN (INTEGRATION_AUTH_SIGNING_KEY not set)"
  say "SERVICE_AUTH  NOT_RUN (INTEGRATION_AUTH_SIGNING_KEY not set)"
fi

for queue in payment.commands.v1 trip.driver.events.v1 trip.matching.events.v1 trip.payment.events.v1 matching.intake.v1; do
  consumers="$(queue_consumers "$queue")"
  [ "$consumers" -eq 1 ] || fail "queue ${queue} must have exactly 1 consumer (observed ${consumers})"
  say "CONSUMER  ${queue}: 1"
done

if "${COMPOSE[@]}" exec -T rabbitmq rabbitmqctl list_bindings 2>/dev/null | grep -q 'driver.release'; then
  fail "obsolete driver.release binding exists; release must use guarded HTTP only"
fi
say "BINDINGS  no driver.release binding"

psql_scalar() {
  local database="$1" sql="$2"
  "${COMPOSE[@]}" exec -T postgres psql -U "${POSTGRES_USER:-postgres}" -d "$database" -tAc "$sql" | tr -d '[:space:]'
}

if [ -n "${INTEGRATION_AUTH_SIGNING_KEY:-}" ]; then
  driver_db="${POSTGRES_DB_DRIVER:-driver_db}"
  driver_state_fingerprint() {
    printf '%s|%s|%s|%s' \
      "$(psql_scalar "${driver_db}" 'SELECT count(*) || '\''/'\'' || COALESCE(sum(version), 0) FROM drivers')" \
      "$(psql_scalar "${driver_db}" 'SELECT count(*) FROM driver_outbox')" \
      "$(psql_scalar "${driver_db}" 'SELECT count(*) FROM driver_runtime_operations')" \
      "$(psql_scalar "${driver_db}" 'SELECT count(*) FROM driver_reservation_history')"
  }
  release_body='{"operationId":"11111111-1111-4111-8111-111111111111","tripId":"22222222-2222-4222-8222-222222222222","driverId":"auth-negative-probe","reservationId":"33333333-3333-4333-8333-333333333333","matchingRound":0,"expectedVersion":0,"correlationId":"auth-negative-probe","schemaVersion":1}'
  probe_release() {
    local token="$1" expected="$2" label="$3" code
    code="$(curl --silent --output /dev/null --write-out '%{http_code}' -X POST \
      -H "Authorization: Bearer ${token}" -H 'Content-Type: application/json' \
      --data "${release_body}" \
      "http://127.0.0.1:${DRIVER_PORT}/internal/driver/reservations/release")"
    [ "${code}" = "${expected}" ] ||
      fail "service-auth ${label} returned ${code} on the Driver release route, expected ${expected}"
    say "SERVICE_AUTH  ${label} rejected (${code})"
  }

  # Real JWT middleware + real internal service route. 401 = authentication
  # failed (audience/lifetime); 403 = authenticated but the TripService policy
  # rejected the role or the exact service subject.
  driver_state_before="$(driver_state_fingerprint)"
  probe_release "$(python3 scripts/local-integration/mint-token.py --role TripService \
    --subject "${INTEGRATION_DRIVER_SERVICE_SUBJECT:-driver-service}" --minutes 5)" \
    403 "wrong TripService subject"
  probe_release "$(python3 scripts/local-integration/mint-token.py --role DriverService \
    --subject "${INTEGRATION_TRIP_SERVICE_SUBJECT:-trip-service}" --minutes 5)" \
    403 "wrong service role"
  probe_release "$(python3 scripts/local-integration/mint-token.py --role TripService \
    --subject "${INTEGRATION_TRIP_SERVICE_SUBJECT:-trip-service}" \
    --audience wrong-integration-audience --minutes 5)" \
    401 "wrong audience"
  probe_release "$(python3 scripts/local-integration/mint-token.py --role TripService \
    --subject "${INTEGRATION_TRIP_SERVICE_SUBJECT:-trip-service}" --expired)" \
    401 "expired token"

  probe_candidate() {
    local token="$1" expected="$2" label="$3" code
    code="$(curl --silent --output /dev/null --write-out '%{http_code}' -X POST \
      -H "Authorization: Bearer ${token}" -H 'Content-Type: application/json' \
      --data '{"tripId":"22222222-2222-4222-8222-222222222222","matchingRound":0}' \
      "http://127.0.0.1:${TRIP_PORT}/internal/trip/candidate-start/check")"
    [ "${code}" = "${expected}" ] ||
      fail "service-auth ${label} returned ${code} on candidate-start, expected ${expected}"
    say "SERVICE_AUTH  ${label} rejected (${code})"
  }
  probe_reserve() {
    local token="$1" expected="$2" label="$3" code
    code="$(curl --silent --output /dev/null --write-out '%{http_code}' -X POST \
      -H "Authorization: Bearer ${token}" -H 'Content-Type: application/json' \
      --data '{"operationId":"44444444-4444-4444-8444-444444444444","tripId":"22222222-2222-4222-8222-222222222222","driverId":"auth-negative-probe","reservationId":"55555555-5555-4555-8555-555555555555","matchingRound":0,"expectedVersion":0,"correlationId":"auth-negative-probe","schemaVersion":1}' \
      "http://127.0.0.1:${DRIVER_PORT}/internal/driver/reservations/reserve")"
    [ "${code}" = "${expected}" ] ||
      fail "service-auth ${label} returned ${code} on reservation reserve, expected ${expected}"
    say "SERVICE_AUTH  ${label} rejected (${code})"
  }
  probe_candidate "$(python3 scripts/local-integration/mint-token.py --role MatchingService \
    --subject "${INTEGRATION_TRIP_SERVICE_SUBJECT:-trip-service}" --minutes 5)" \
    403 "wrong MatchingService subject"
  probe_reserve "$(python3 scripts/local-integration/mint-token.py --role MatchingService \
    --subject "${INTEGRATION_TRIP_SERVICE_SUBJECT:-trip-service}" --minutes 5)" \
    403 "wrong MatchingService subject"
  probe_candidate "$(python3 scripts/local-integration/mint-token.py --role TripService \
    --subject "${INTEGRATION_MATCHING_SERVICE_SUBJECT:-matching-service}" --minutes 5)" \
    403 "candidate wrong service role"
  probe_reserve "$(python3 scripts/local-integration/mint-token.py --role TripService \
    --subject "${INTEGRATION_MATCHING_SERVICE_SUBJECT:-matching-service}" --minutes 5)" \
    403 "reserve wrong service role"
  driver_state_after="$(driver_state_fingerprint)"
  [ "${driver_state_before}" = "${driver_state_after}" ] ||
    fail "negative service-auth probes mutated Driver state (before='${driver_state_before}' after='${driver_state_after}')"
  say "SERVICE_AUTH  negative controls caused no Driver mutation"
else
  say "SERVICE_AUTH  negative controls NOT_RUN (INTEGRATION_AUTH_SIGNING_KEY not set)"
fi

trip_pending="$(psql_scalar "${POSTGRES_DB_TRIP:-trip_db}" 'SELECT count(*) FROM trip_outbox WHERE "Status" = '\''PENDING'\''')"
legacy_retired="$(psql_scalar "${POSTGRES_DB_TRIP:-trip_db}" 'SELECT count(*) FROM trip_outbox WHERE "Status" = '\''RETIRED'\''')"
legacy_quarantined="$(psql_scalar "${POSTGRES_DB_TRIP:-trip_db}" 'SELECT count(*) FROM trip_outbox WHERE "Status" = '\''QUARANTINED'\''')"
cleanup_unconfirmed="$(psql_scalar "${POSTGRES_DB_TRIP:-trip_db}" 'SELECT count(*) FROM trip_cleanup_intents WHERE "ConfirmedAt" IS NULL')"
driver_pending="$(psql_scalar "${POSTGRES_DB_DRIVER:-driver_db}" 'SELECT count(*) FROM driver_outbox WHERE "DeliveryState" IN ('\''PENDING'\'','\''RETRY_WAIT'\'')')"
payment_unsent="$(psql_scalar "${POSTGRES_DB_PAYMENT:-payment_db}" 'SELECT count(*) FROM payment_events WHERE sent_at IS NULL')"
matching_pending="$(psql_scalar "${POSTGRES_DB_MATCHING:-matching_db}" 'SELECT count(*) FROM matching_outbox WHERE "DeliveryState" IN ('\''PENDING'\'','\''RETRY_WAIT'\'')')"

say "OUTBOX  trip pending=${trip_pending} retired=${legacy_retired} quarantined=${legacy_quarantined}"
say "CLEANUP unconfirmed obligations=${cleanup_unconfirmed}"
say "OUTBOX  driver pending/retry=${driver_pending}; matching pending/retry=${matching_pending}; payment unsent=${payment_unsent}"

if [ "$trip_pending" -gt 0 ] || [ "$driver_pending" -gt 0 ] || [ "$matching_pending" -gt 0 ] || [ "$payment_unsent" -gt 0 ]; then
  say "WARN   pending outbox work exists; inspect durable rows before claiming a drained profile"
fi

if [ "$legacy_quarantined" -gt 0 ]; then
  if [ "${INTEGRATION_STRICT_ACCEPTANCE}" = "1" ]; then
    fail "unexpected quarantined legacy release rows=${legacy_quarantined}; reconcile before acceptance (see infra/integration/README.md runbook)"
  fi
  say "WARN   quarantined legacy release rows=${legacy_quarantined}; inspect trip_outbox and reconcile before accepting this environment"
fi
if [ "$legacy_retired" -gt 0 ]; then
  say "WARN   retired legacy release rows=${legacy_retired}; confirm each matching ReleaseReservation obligation is confirmed or still pending"
fi

say "LOCAL_INTEGRATION_READY (not a production or E2E proof)"
say "Main/remote CI, real credentials and two-device execution remain separate gates."
