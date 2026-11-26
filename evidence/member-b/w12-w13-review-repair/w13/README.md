# Corrected W13 harness and evidence revision

Use this revision's runners and corrected publications. The original
`../../w13-performance/` directory is retained historical evidence, including its
defective measurement/exit logic and superseded interpretations. Its original
245-entry manifest remains unchanged. Do not use its old runner exit codes,
redelivery zeros, mean-as-median labels or drain prediction claims as acceptance.

## Runners

Run from this directory on the Windows Docker Desktop host with Python and Git
Bash available. Use a new RUN_ID for each execution; runners refuse to overwrite
results or replace existing resources. Run performance campaigns sequentially.

```powershell
$env:RUN_ID = 'fresh-review-run'
$env:W13_COMMIT = (git rev-parse HEAD)
$env:MATCHING_IMAGE = 'b-repair-matching:w12'
python scripts/run-consumer-experiments.py
```

```bash
RUN_ID=fresh-review-run IMAGE=b-repair-driver:w12 RATES=50 DURATION=10s WARMUP_DURATION=5s \
  bash scripts/run-open-model.sh
```

Images must be built from this repair branch using `backend/Dockerfile` and a
source revision label. Retained build logs and immutable image IDs are under
`../validation/`. Test databases/brokers are disposable local resources; no
production endpoint is involved. Consumer management/AMQP ports are 15683/15684;
Driver HTTP is 58092. Cleanup targets captured resource IDs, never an unrelated
container with the same name. Test credentials are generated per run and are not
written to evidence.

Consumer default campaigns are 2,000 unique inputs at 1/2/4 real Matching hosts,
then a 1,000-input consumer-absence recovery schedule. Driver/Trip authorities
are intentionally unreachable for intake: terminal assignment is not measured.
The declared drain bound defaults to 300 seconds. `DRAIN_TIMEOUT_SECONDS=0.1`
is used only for the retained deliberate timeout failure control.

## Measurements and executable gates

`benchmark-gates.py` is the exact validator called by both revised runners.
Its CLI exits 2 for missing/corrupt data and 3 for invariant failures. The
consumer runner records the failure class and exits nonzero (normally 1).
The shell preserves an
actual nonzero k6 exit (including threshold exit 99) before downstream audits.
Raw summaries, logs, final database counts and audits survive failed runs.

k6 gates require zero HTTP failures/drops/unclassified responses, all checks
passing, matching response/iteration/database counts, zero duplicate active
assignments and zero negative decisions. Offered iteration totals allow the
executor's one boundary iteration. Achieved-rate tolerance is 2% or one boundary
iteration divided by duration, whichever is larger. Latency confirmation uses a
fresh baseline p95 times 1.5 rounded up, explicitly a host-specific exploratory
guard. The rate of HTTP failures is read from `value` in k6 0.54 summary export.

Consumer gates require complete routed workload, exact input/round/receipt
totals, empty final ready/unacked queue, bounded drain and no extra durable
effect. Redelivery reads the actual **queue-cumulative** `message_stats.redeliver`
counter, retaining raw baseline/end management JSON and subtracting the two
measured values. A warmup delivery initializes real counters before measurement;
absent data is NOT_MEASURED and fails. Final sampling waits for the expected ACK
count as well as an empty queue, with bounded settling and recorded polling
latency. A forced redelivery in a separate temporary queue proves the detector;
an independent real Matching duplicate/redelivery control verifies one stored
business effect. Redelivery and duplicate effects are different measurements.

## Publications and controls

- [Corrected distance/compute statistics](corrected-progressive-summary.md) and
  full precision CSVs are generated from retained historical aggregates by
  `scripts/check-progressive-statistics.py`; `--check` validates every table.
- [Corrected backlog interpretation](corrected-backlog-interpretation.md) uses
  retrospective accounting. Independent recovery prediction is NOT_MEASURED.
- `runner-negative-controls/` retains copies of real results deliberately
  corrupted for CLI gate tests, an extracted original shell-function proof,
  and a false-prediction publication control. These are labeled UNIT/COMPONENT;
  actual failed k6 and consumer runs remain separately labeled real executions.
- `redelivery-positive-control/` and `corrected-consumer-results/` retain fresh
  RabbitMQ/PostgreSQL controls and campaigns. `k6-results/` includes both passing
  and deliberately invalid runs. First exploratory runs are not silently replaced.

Historical raw data cannot supply pooled observation medians or end-to-end
assignment-time quantiles; both remain NOT_MEASURED. One geographic fixture
family and three authority seeds do not constitute three geography datasets.
Equal-budget comparisons remain primary; uncapped nearest is a different-cost
sensitivity series. No Progressive superiority or production SLO is asserted.

C consumer topology remains TEAM_DEPENDENCY; A/C interpretation is PENDING;
Team G1/M2 are NOT_PROVEN. This revision authorizes neither relay activation nor
W14 broker-node/quorum testing.
