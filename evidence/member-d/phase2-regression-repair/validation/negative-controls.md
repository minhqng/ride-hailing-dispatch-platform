# Host validation and negative controls

At executable checkpoint `d76f6ef371a004b566f457b049371a047b1364bd`:

- Recovery oracle: 19/19 Python tests pass, including skipped refetch, wrong actual route/role/trip/reservation/round/session, duplicate measured Accept/Start/Complete and the old defective missing-assignment Accepted screen.
- Evidence validator: 10/10 Python tests pass. The two new controls reject a duplicate manifest path and a missing required repository reference; existing byte, missing-file and broken-link controls remain active.
- Receipt runner: 2/2 Python tests pass, covering distinct missing-device receipts and XML identity/failure aggregation.
- W09 host wrapper contracts: 45/45 pass in a fresh run under ignored `android/build/wrapper-contract-r07/`. These use fake ADB and do not prove process death or connected Android behavior.

The historical broken references are identified one by one in `../historical/correction-addendum.md`; the validator's general broken-link check was not disabled. The two connected attempts produced unique receipts with `MISSING` XML and nonzero status because no device was online; see `connected-summary.json`.
