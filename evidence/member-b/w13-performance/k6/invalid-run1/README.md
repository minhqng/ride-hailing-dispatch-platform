# Invalid exploratory k6 runs — retained, not used

These outputs are retained because inconvenient or failed runs are not silently
discarded. They are **not** evidence for any performance claim.

1. The first attempt failed before executing k6: Git Bash rewrote the
   container-internal script path to `C:/Program Files/Git/scripts/...`, so k6
   could not load the workload. All runs exited 255.
2. The second attempt executed but reused the same trip/reservation UUIDs across
   rate stages while changing only the Driver id. The Driver reservation history
   identity is global, so later stages produced expected
   `DifferentReservationConflict` outcomes (roughly half the requests). The
   workload was corrected with a `RUN_OFFSET` per rate, which is the version
   used for the reported results.

The corrected results are in `../raw-results/`; the invalid runs remain here with
their raw logs and invariant files for audit.
