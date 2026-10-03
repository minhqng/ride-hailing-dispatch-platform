# W2 platform review

Canonical docs unchanged. Envelope/trace contracts, durable topology with
queues/bindings/retry/DLQ, development trace with outbound HTTP, optional collector,
container healthchecks and Compose CI smoke are implemented.

Local checks are static only. This Windows host has no usable Docker daemon or
.NET SDK. Real broker, Compose and trace results must come from PR Actions;
a workflow definition does not count as a successful test. A/B review pending.

Second review: bind all published local development ports to 127.0.0.1.
Docs 02 section 21.4 requires an explicit boundary for debug/fault routes.
Platform CI checks the resolved Compose host_ip for every published port.
Exposing a demo externally requires authenticated routing/TLS configuration.
