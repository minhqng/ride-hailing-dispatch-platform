# Member C W2-W4 review evidence

- W2: platform, message identity, topology and sample trace.
- W3: reusable bearer baseline, negative HTTP security tests, real dependency
  isolation, secret scan and registration draft.
- W4: guarded Payment operation ledger, deterministic modes, persisted results,
  concurrency/restart tests and Notification authority boundary.
- W12: OTel resource identity/context, Payment/Notification spans and metrics,
  broker queue/latency metrics, Grafana dashboard and Pickup-PIN secrecy/rate
  support. Core Gate is not claimed; see
  `w12-otel-pin-security/README.md` for exact evidence and remaining A/D gaps.

Canonical docs are unchanged. W1 is skipped as requested. PRs are stacked in
W2 -> W3 -> W4 order. No live Saga, Identity issuance, FCM or production payment
integration is claimed. Cross-team review remains pending.

Local machine lacks .NET SDK and a usable Docker daemon. Static validation runs
locally; actual runtime results are retained by GitHub Actions. See each PR and
`review-results.md` for final execution evidence when available.
