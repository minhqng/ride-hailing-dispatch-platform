# Member C review evidence

- W2: platform, message identity, topology and sample trace.
- W3: reusable bearer baseline, negative HTTP security tests, real dependency
  isolation, secret scan and registration draft.
- W4: guarded Payment operation ledger, deterministic modes, persisted results,
  concurrency/restart tests and Notification authority boundary.
- W12: OTel resource identity/context, Payment/Notification spans and metrics,
  broker queue/latency metrics, Grafana dashboard and Pickup-PIN secrecy/rate
  support. Core Gate is not claimed; see
  `w12-otel-pin-security/README.md` for exact evidence and remaining A/D gaps.
- W13: frozen consumer-count profiles, broker/outage harness, notification-loss
  convergence, capture-failure receipt, PIN privacy scan, security regression and
  evidence export. Docker/device gates remain unexecuted. See
  [`w13-experiments/README.md`](w13-experiments/README.md).
- W14: isolated 3-node RabbitMQ quorum/reconnect profile, recorded node-loss
  acceptance run, and Mobile payload/privacy/release-faultpoint checks; see
  `w14-rabbit-ha/`.
- W15/W16: report contribution, oral defense and the final three-round rehearsal
  under `final/`. A/B/D review and Core Gate sign-off remain external.

Canonical docs are unchanged. W1 is skipped as requested. PRs are stacked in
W12 -> W13 -> W14 -> W15 -> W16 order. No live Saga, Identity issuance, FCM or
production payment integration is claimed. Cross-team review remains pending.

Local validation uses .NET SDK 10.0.100, Python 3.12 and Docker engine 28.3.3 in
WSL `CodexDocker`. Live Firebase/device delivery and A/B/D human review are not
claimed; each evidence README lists its unexecuted gates.
