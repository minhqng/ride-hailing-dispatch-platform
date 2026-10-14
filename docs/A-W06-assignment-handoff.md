# A-W06 Trip assignment handoff

Base: `02593bdb378c64dfcceed915f4ded5a3d13361da` (`origin/main`, W05).
Branch: `feature/A-W06-trip-assignment`.

## Delivered

- `RecordDriverReservationHandler` is registered in the Trip host. It accepts a
  confirmed reservation with the persisted attempt's Trip/Driver/reservation/round
  identities and **Trip** expected version. It uses the existing aggregate and
  repository, with a fresh context per invocation.
- Exact current `DRIVER_RESERVED` replay precedes the expected-version guard and
  does not write. Wrong round, occupied assignment, terminal state and stale
  expected version cannot overwrite authoritative state.
- Database OCC arbitrates competing writers. After conflict, a fresh committed
  read distinguishes an exact replay from a rejected assignment. A transport
  failure around commit returns replay only when committed truth proves it;
  otherwise the outcome is `Unknown`. Retry must preserve the same command.
- The production host wiring is covered by CreateRide HTTP → DI-resolved handler
  → PostgreSQL → authenticated Rider snapshot HTTP readback.
- Existing Rider navigation, repository, active Trip screen and terminal mapping
  are reused. Inconsistent assignment pairs and MATCHING with an assignment fail
  closed. RECOVERING labels its retained identity as the previous driver.
- No new migration is needed: W05 already owns assignment columns. A real upgrade
  test inserts a W4 row before the lifecycle migration, upgrades it, checks
  preserved identity/fare/version, and records an assignment through the handler.

## Driver contract review (A-W06-01 / A-W06-05)

Reviewed `origin/leader/quality/B-W06` at
`1739807af9fe600ba4e7c6b604852723e617777d` as reference only.

| Boundary | Finding / caller obligation |
| --- | --- |
| Authority | Driver PostgreSQL row, locked with `SELECT ... FOR UPDATE`; projection is not authority. |
| OCC | AVAILABLE plus expected Driver version; guarded update advances exactly once. Driver version is separate from Trip version. |
| Retry | Same Driver/Trip/reservation binding returns ReplaySuccess before the version guard. Contradictory binding conflicts. |
| UNKNOWN | DependencyUnavailable can follow a durable commit. Retain the attempt identities and reconcile/retry; never assign another driver on that evidence alone. |
| Trip write | Only confirmed Reserved/ReplaySuccess may invoke the Trip handler. A rejected Trip write is not permission to release an accepted or progressed assignment. Inspect current state and use the guarded workflow. |
| Release | Must carry exact Trip/reservation identity. W06 reserve service is not an HTTP reserve/release API; remote reconciliation/fencing remains a B-W07 integration dependency. |
| CON-01 | B's harness asserts one winning Driver row and conflicts for losers (2/10/50/100 contenders). This branch independently proves Trip-side competing writes, exact replay and cancellation races on PostgreSQL. It does not claim a combined cross-service run of B's branch. |

No B/C/D commits or source were imported. Driver reservation transport, Matching
producer and saga compensation are not fabricated in the Trip service. The new
handler is an internal application operation; future authenticated ingress must
validate the confirmed Driver result and persisted attempt before calling it.

## Verification

Local environment: .NET SDK 10.0.100, PostgreSQL 18.6 via Testcontainers on Docker
in WSL, Android Studio JBR and installed Android SDK.

- Final Trip suite: **204 passed, 0 failed, 0 skipped**.
- Android: **293 tests, 0 failures/errors**; lint, assembleDebug and
  `:presentation:compileDebugAndroidTestKotlin` passed.
- Trip tests include synchronized concurrent UPDATEs with independent contexts,
  same/different identity, cancellation race, R0 arriving in R1, stale version,
  terminal retained identity, pre-write failure, lost acknowledgement after
  commit, restart replay, upgrade migration and host/API readback.
- Earlier Trip run: 200 passed before four additional cases were added.
- A full-solution run was also attempted. It overlapped the final Trip run and
  encountered a Windows testhost file lock while rebuilding Trip.Tests. Matching's
  pre-existing Redis timeout test also failed during its setup PING through WSL.
  This is not evidence of a green full backend suite; consult PR CI separately.
- Instrumentation was compiled, not run on a device.

Reproduce the Trip suite from `backend` with a working Docker engine:

```powershell
dotnet test tests/Trip.Tests/Trip.Tests.csproj -c Release --logger trx
```

The local WSL connection used process-local `DOCKER_HOST` and
`TESTCONTAINERS_HOST_OVERRIDE`; no test fixture or production configuration was
changed to bypass PostgreSQL. Existing backend CI also runs the full suite twice.

## Review and remaining team integration

The A-owned assignment and Rider changes are ready for PR review; RHI-003 has
real PostgreSQL proof. Independent reviewer approval is still pending.

The full A-W06-M03 / M0 two-device exit is **not demonstrated** by these tests.
It still needs the integrated Matching/Driver transport and Offer producer,
Driver UI, production Identity/JWT and two connected devices. Driver public
profile/vehicle fields are not in the current Trip snapshot, so the Rider card
shows only the canonical reference, without invented vehicle/ETA/PIN data.

Before marking the whole team milestone complete: run the real Driver contention
flow through Matching and this handler, verify winning and losing Trip rows,
then rehearse Create → reserve → accept → ready/start → complete → detail on
Rider and Driver devices. No M0 or whole-project completion is asserted here.
