# Breaker completion ownership

Root cause: locked mutable fields did not identify which admitted operation owned a completion. An older success could clear a newer open state; an older cancellation could release another probe.

`validation/r2-before.log` records two failures and one passing schedule against the defective breaker with controlled overlapping HTTP tasks. `validation/r2-after.log` records the initial 14 passing breaker/protocol cases after repair. Follow-up coverage exercises the actual Program registration and HTTP authority type, dependency timeout, typed half-open denial, caller shutdown cancellation, old failure after recovery and repeated completion/disposal.

Each admission is an owner-bound, generation-bound lease with an atomic single-completion guard. Opening, probe acquisition, probe cancellation and recovery advance the generation. Stale completions cannot update a newer generation. Only the current probe closes/reopens/releases its slot. The breaker retains no lease collection; locks cover admission and state mutation, never HTTP I/O.

Correctness scheduling uses manual time and task-completion barriers, not elapsed-time sleeps. Dependency timeout counts as failure; caller cancellation disposes only its own admission and preserves uncertainty. Existing singleton process-local lifetime remains unchanged.
