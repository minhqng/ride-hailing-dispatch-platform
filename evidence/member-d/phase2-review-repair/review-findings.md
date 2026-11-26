# D Phase 2 review findings — repair status

Branch base: `bb34a69dac1b6c037c531ddf3fd718b52df28aaa` (24 inherited commits above `f32aa6b`).
This branch (`leader/repair-d-phase2-review-findings`) contains only additive repairs.

| ID | Finding | Status | Evidence |
|---|---|---|---|
| F-01 | Android Accept adapter missing although `POST /driver/trips/{tripId}/accept` exists | Adapter implemented, tested, wired; production action stays fail-closed without canonical Offer/session authority | [accept-contract](accept-contract.md), [accept-transport](accept-transport-proof.md), [identity](accept-identity-and-reconciliation.md), [regression](accept-regression.md) |
| F-02 | Driver recovery oracle was tautological (constant trip identities, computed destination string, PASS on stale Accepted UI) | Probe rewritten to host the real `RideHailingNavHost` with fixture repositories; Python oracle validates independent observations and rejects stale state | [before/after](recovery-oracle-before-after.md), [positives](recovery-positive-scenarios.md), [controls](recovery-negative-controls.md), [navigation](actual-navigation-proof.md) |
| F-03 | Production Pickup PIN copy told the Driver to enter a PIN although no PIN entry is hosted and no challenge transport exists | Honest verification-unavailable copy; Start remains server- and state-guarded; cross-path duplicate and re-arm tested | [pickup UX](pickup-unavailable-ux.md), [PIN proof](pin-privacy-and-submit-proof.md) |
| F-04 | Historical evidence overclaims (Accept replay 0/0/0, fresh tracking coordinator, R8 runtime acceptance, 545 ms startup, failed-superseded XML, 371-file count) | Corrected additively; original bytes preserved | [correction ledger](historical-evidence-corrections.md) |
| F-05 | Manifest/link/external-hash integrity | Bounded validator added; counts recomputed; external drift classified (append-only, recorded bytes recovered) | [external integrity](external-artifact-integrity.md), [link validation](evidence-link-validation.md) |
| F-06 | Remaining platform proofs | Permission permanent denial, session/logout FGS fencing, explicit rotation, true sw600, background FGS rejection executed; TalkBack remains a human task | [permission](permission-permanent-denial.md), [session](session-switch-fgs-proof.md), [rotation](rotation-and-adaptive-proof.md), [background FGS](background-fgs-policy.md), [manual](remaining-manual-acceptance.md) |

Not reopened: verified W14 source was left intact except for the F-03 copy fix; no W15 work started.
