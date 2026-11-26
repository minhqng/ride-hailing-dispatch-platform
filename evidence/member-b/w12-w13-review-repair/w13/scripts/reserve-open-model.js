// B-W13-02/03/04: constant-arrival-rate workload against the authenticated
// Driver reserve endpoint. Open model: offered load is independent of response
// duration. Every iteration uses a unique pre-seeded Driver and a deterministic
// (tripId, reservationId) pair, so a run must produce exactly one RESERVED row
// per successful request and zero business conflicts.
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import exec from 'k6/execution';

const BASE_URL = __ENV.BASE_URL;
const TOKEN = __ENV.TOKEN;
const RATE = Number(__ENV.RATE || '10');
const DURATION = __ENV.DURATION || '30s';
const DRIVER_COUNT = Number(__ENV.DRIVER_COUNT || '5000');
const DRIVER_PREFIX = __ENV.DRIVER_PREFIX || 'perf-driver';
const PRE_VUS = Number(__ENV.PRE_VUS || '50');
const MAX_VUS = Number(__ENV.MAX_VUS || '200');
const P95_MS = __ENV.P95_MS;
const RUN_OFFSET = Number(__ENV.RUN_OFFSET || '0');

const reserved = new Counter('reserved_success');
const businessConflicts = new Counter('business_conflicts');
const validationFailures = new Counter('validation_failures');
const unknownResponses = new Counter('unknown_responses');

export const options = {
  scenarios: {
    reserve_open_model: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: PRE_VUS,
      maxVUs: MAX_VUS,
      gracefulStop: '5s',
    },
  },
  thresholds: {
    checks: ['rate==1'],
    http_req_failed: ['rate==0'],
    dropped_iterations: ['count==0'],
    unknown_responses: ['count==0'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(50)', 'p(95)', 'p(99)', 'max'],
};

if (P95_MS) {
  options.thresholds['http_req_duration'] = [`p(95)<${P95_MS}`];
}

export default function () {
  // k6 provides a globally unique per-scenario iteration index across VUs.
  const ordinal = (exec.scenario.iterationInTest % DRIVER_COUNT) + 1;
  const driverId = `${DRIVER_PREFIX}-${String(ordinal).padStart(6, '0')}`;
  // Trip/reservation identities must be unique across every run of the same
  // database; the Driver id only needs to be unique inside its seeded prefix.
  const numeric = RUN_OFFSET + ordinal;
  const hex = numeric.toString(16).padStart(12, '0');
  const tripId = `00000000-0000-4000-8000-${hex}`;
  const reservationId = `10000000-0000-4000-8000-${hex}`;
  const operationId = `20000000-0000-4000-8000-${hex}`;
  const correlationId = tripId;
  const body = JSON.stringify({
    operationId,
    driverId,
    tripId,
    reservationId,
    matchingRound: 0,
    expectedVersion: 0,
    correlationId,
  });
  const response = http.post(
    `${BASE_URL}/internal/driver/reservations/reserve`,
    body,
    {
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${TOKEN}`,
      },
      tags: { name: 'driver_reserve' },
    },
  );
  let outcome = '';
  try {
    outcome = response.json('outcome') || '';
  } catch (error) {
    outcome = '';
  }
  check(response, {
    'http 200': (r) => r.status === 200,
    'reserved': () => outcome === 'Reserved',
  });
  reserved.add(outcome === 'Reserved' ? 1 : 0);
  businessConflicts.add(0);
  validationFailures.add(0);
  unknownResponses.add(outcome === 'Reserved' || outcome === 'DifferentReservationConflict' ||
    outcome === 'VersionConflict' || outcome === 'NotAvailable' || outcome === 'DefinitivelyRejected' ||
    response.status === 400 ? 0 : 1);
  if (outcome === 'DifferentReservationConflict' || outcome === 'VersionConflict' ||
      outcome === 'NotAvailable' || outcome === 'DefinitivelyRejected') {
    businessConflicts.add(1);
  }
  if (response.status === 400) validationFailures.add(1);
}
