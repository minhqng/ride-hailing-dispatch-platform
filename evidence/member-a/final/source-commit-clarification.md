# A release source-commit clarification

Status: post-integration clarification, 2026-11-26. The historical manifest and
verification record are unchanged.

## The discrepancy

- `release-manifest.json` records `sourceCommit`
  `983628856c90c73a08aed707c5c8038627d765de` (generated 2026-11-25T17:37:41Z).
- `release-verification.md` says the suites were measured at code commit
  `1b160a785f75a2f41470301a0c53c0eb5f9deb7b`; the rehearsal summary
  `rehearsal/local-a-final-20261126-r1-summary.json` records the same SHA with
  `worktreeDirty=false`.

## Explanation

Both commits are on the A W16 member branch, not on integrated `main`:

- `1b160a7` is the earlier merge of the A W15 tree into A W16 and is an
  ancestor of `9836288`.
- `9836288` is the merge of the C W16 branch into A W16. The manifest was
  generated at that later tree.
- The A release tag `member-a-w16-release` resolves to
  `8dc82bba695cf8be3ef8540e2e3fee7cdf8cb9fe`, the documentation commit that
  froze the manifest after `9836288`.

The verification document therefore describes the executed rehearsal at
`1b160a7`, while the manifest describes the 41-file evidence set as it stood at
the later merge `9836288`. Neither SHA is the integrated delivery baseline
`ba89548` (`bd01832` code tree), whose separate verification is recorded in
`docs/INTEGRATION-2026-11-26.md`.

This note does not rewrite either historical file and does not extend the A
manifest or verification to the integrated tree.
