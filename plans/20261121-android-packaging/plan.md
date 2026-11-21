---
title: Verified Android contribution packaging and stacked PR delivery
status: completed
priority: P1
effort: medium
branch: feature/D-W14-accessibility-adaptive
created: 2026-11-21
---

# Outcome and boundaries

Publish the existing accessibility/native-map contribution as one incremental PR
against `feature/D-W13-process-death-api36`, with preserved source, technical
commits, clean-checkout builds and an honest continuation checklist.

Include existing strict accessibility checks, native MapLibre/OpenFreeMap,
pickup/dropoff selection and the existing CreateRide integration. Repair only
confirmed packaging/integration defects. Do not implement the remaining manual
TalkBack, permissions/FGS, Driver regression, redesign, search or routing backlog.
Do not rewrite history, change Git identity, force-push or merge.

# Execution and acceptance

- [x] Inventory all original 7 modified and 15 untracked files with hashes;
  verify W13 ancestry and parent PRs; preserve the five original T1 files.
- [x] Audit canonical contracts and implementation; validate original archives.
- [x] Resolve confirmed gate defects and run focused/local regression checks.
- [x] Review and commit explicit source/test/evidence-index paths.
- [x] Verify dependency resolution, Android compilation, JVM tests and R8 from
  a detached worktree at the committed source revision, without copied source.
- [x] Audit full incremental diff, push without force, create exactly one
  stacked PR, verify remote metadata/diff/checks and preserve parent refs.
- [x] Reconcile all D-W14-01 through D-W14-13 items in the evidence handoff.

Delivered: [PR #104](https://github.com/minhqng/ride-hailing-dispatch-platform/pull/104).
Remote head/base, 26 incremental files, commit inventory, unique open PR and
unchanged W12/W13 refs were verified. GitHub Android CI was IN_PROGRESS at the
publication audit; no CI PASS is claimed. Remaining platform work stays in the
handoff and is not started by this packaging task.

Dependency: PR #103, which depends on PR #102. Full system and manual platform
acceptance remain separate from publishing this completed contribution.

Evidence and handoff: [verification](../../evidence/member-d/w14-packaging/verification.md).
Machine-local raw receipts are indexed there; they are not shared CI artifacts.
Rollback: revert only these new commits through normal review; retain prior history.
