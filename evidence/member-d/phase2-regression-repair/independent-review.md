# OpenCode targeted source review disposition

A standalone read-only OpenCode session reviewed the R-01/R-02/R-05 source at `8725b00` and returned eight findings. The session log remains local under ignored `android/build/opencode-targeted-review.log`; it contains workstation paths and is not committed. A follow-up session could not start because the configured OpenCode free model quota was exhausted. The findings were checked against source before disposition:

1. **Cross-reservation Accept result (medium): fixed.** `DriverOfferViewModel.accept()` now calls `reconcileFor(ready.context)`; an interaction test injects an unrelated global result and rejects it.
2. **Finite unresolved old-session ledger (medium): open.** The 32-record safety bound can eventually block an unrelated new operation. Records cannot be discarded solely to free capacity, and the current backend does not expose a safe old-session result query. R-05 is PARTIAL.
3. **Older authorized record masks newer acknowledgement (medium): bounded by scoped reads.** Offer loading, status check and post-submit reconciliation now use `reconcileFor` when a current context exists. Global reconciliation remains for context-free recovery and can only report one pending record; no full historical drain is claimed.
4. **Context mismatch retains an uncertain record (low): intentionally fail-closed.** A changed grant or command cannot replay the old operation. A definitive canonical supersession may clear it; an unproven mismatch does not.
5. **Retry marker after uncertain dispatch (low): UX fixed.** A second retry is hidden and fenced until an explicit read-only status check re-arms it.
6. **Malformed operation ID could poison storage (low): fixed.** The store validates canonical UUID form before writing; a regression test proves invalid input leaves the ledger empty.
7. **Contrast test naming (low): documentation clarified.** The `outline` token is used by Login supporting text; the test exercises the actual production token. Device ATF remains outstanding.
8. **Resize negative control (low): limited proof.** The new test rejects an ineffective identical request before sending `wm size`; it does not prove platform handling of a command accepted but ignored by the OS. Device execution remains outstanding.

## 2026-11-26 follow-up disposition

Finding 2 is resolved locally: the backend now exposes `POST /driver/runtime-operations/query`; the Android client retires only `NotFound` or exact `Committed` stale records and retains `NotOwned`, mismatched echoes and failures; the reservation being processed is never queried. Adapter 25/25, interaction 10/10, backend pure 7/7. Live authenticated two-device execution remains the only R-05 gate.
