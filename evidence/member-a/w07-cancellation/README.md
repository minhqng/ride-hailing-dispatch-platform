# A W7 / B W7 cancellation proof

Run: 2026-10-17, official .NET SDK 10.0 container, PostgreSQL 18.6.
A input: `d2c6bdf` (includes A-W7 `c362fde`); B input: `5efc61f0a1c02bf7ae06de5e549700338a8732f2`.
This temporary integration checkout was not pushed into either production branch.
Driver/Matching production and test directories were selected exactly from B's input after merge conflicts;
Trip and shared dependencies came from A's input. No production cross-service project reference was added.

Result: **2 passed, 0 failed, 0 skipped**. Both scenarios use separate real Trip and Driver databases.

| Scenario | Final Trip | Final Driver |
| --- | --- | --- |
| Reserve A -> record assignment -> cancel -> exact cleanup -> reserve B -> late release A | CANCELLED | RESERVED(B), version 3, B's Trip id retained |
| Reserve A -> cancel before A evidence -> late reservation cleanup -> release A -> reserve B -> late release A | CANCELLED, no reactivation | RESERVED(B), version 3, B's Trip id retained |

Assertions use A's persisted cleanup identity as B's ReleaseDriver request, then read both authorities.
This proves exact fencing with the real B application service. It does not assert remote transport,
automated cleanup dispatch, or human B approval.

## Reproduce in a disposable checkout

1. Create a detached worktree at A input above; merge B input with `--no-commit --no-ff`.
2. Resolve the B-owned directories exactly from B input with `git restore --source=<B input> --staged --worktree`
   for `backend/src/Services/Driver`, `backend/src/Services/Matching`, `backend/tests/Driver.Tests`,
   and `backend/tests/Matching.Tests`. There are no other unresolved paths in this run.
3. Copy the adjacent `TripCancellationFenceProof.cs` into `backend/tests/Driver.Tests/`.
4. Add a TEST-ONLY project reference to `../../src/Services/Trip/Trip.csproj` with alias `TripSvc`
   in `Driver.Tests.csproj`; production service projects remain independent.
5. In the official SDK container with Docker available, run:
   `dotnet test backend/tests/Driver.Tests -c Release --filter FullyQualifiedName~TripCancellationFenceProof --logger trx`.

TRX SHA256: `99c1aecdac88c3e82fe390ee14bac637f9ba2be9347c01407033b1523b0e3fb3`.
The ordinary A-W7 suite also covers rollback after SaveChanges before commit, duplicate cancel,
version/ownership conflicts, cancel/reserve concurrency, and late reservation dedup.
