# Project integration review against Docs 00–05D

Review date: 2026-11-26. Remote `main` remains `f32aa6b14c441650242d603b039bf1f096861bd8`. The A W16 and C W16 heads are stream checkpoints; neither contains the reviewed B stack or the original D W14 stack. A/C release tags therefore do not establish the integrated Core Gate required by Docs 03 and 04. No open PR had a GitHub review decision at inspection time.

The documented M2/Core Gate needs an authenticated two-device ride through Driver Offer/Accept, Pickup PIN, Start/Complete, process recovery and failure injection. The C checkout still wires production Driver Offer to `UnavailableDriverOfferRepository`; the A-owned PickupChallenge positive Start path and C-owned identity/FCM integration remain cross-team dependencies. This D repair does not invent those authorities. Docs 03 §19.2 also requires build, fast tests, relevant integration and review before critical PR merges.

Remote PR stack review found that #101 had a very large diff and CI blocked by GitHub billing, #107 had a Payment broker-outage timeout, and #113/#115 checks could not start because of billing. The C W16 evidence itself says its tag is at old commit `073513d` and its 76-file checksum excludes source and later review fixes, while its review checklist still marks tag/checksum PASS. That inconsistency needs reconciliation before treating C W16 as a release artifact. The B and D PRs #101–#105 remain open. The user-authorized removal of `codex/` renamed ten A/C branches without changing their SHAs and closed PRs #106–#115 under GitHub's branch-rename behavior; no PR was merged.

Local baseline testing was limited by the workstation: Docker daemon was unavailable for .NET Testcontainers, and Android connected suites had no device. A full .NET test attempt against the C W16 checkout was stopped after failures from missing Docker and `/bin/sh` on Windows; these failures do not establish application behavior. The D candidate's full Android JVM, lint and builds pass at the exact checkpoint in `validation/jvm-summary.json`, while its connected acceptance remains blocked.

Do not declare M2, M3, W15 entry or production readiness from stream-specific unit results. Integrate the reviewed stacks only after their own review/CI gates and the D connected regression are complete, then run the documented end-to-end acceptance on the integrated tree.

## D repair update (2026-11-26)

The D candidate at `5265525` now passes its specified connected profile: presentation 196/196 (including the five original accessibility identities) and app 6/6 (the two original resize identities plus session/FGS fencing) on API 36 1080x1920@420; full JVM 740/740; R8 startup smoke PASS. See `validation/connected-evidence.md`. The server-authoritative Accept operation query removes the 32-record stale-session limitation without eviction.

The integrated Core Gate/M2/M3 statement above is unchanged: the A/C W16 heads still do not contain the reviewed B or D stacks, and the authenticated two-device journey, manual TalkBack and Docker-backed backend integration remain open.
