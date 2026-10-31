# Complete dependency classification

Root cause: the original HTTP adapter recorded success before JSON parsing. Each malformed HTTP 200 reset the previous failure; exceptions then added only one failure. Empty/unsupported bodies could reset without adding a failure at all.

`validation/r1-before.log` records eight failing regression cases against unchanged original source. The tests exercise the actual HTTP adapter and manual-clock breaker, including empty, malformed, unsupported and incomplete reserve/query bodies. The first corrected run (`validation/r1-after.log`) passed 18 protocol/transport tests with real PostgreSQL/Redis fixtures for the transport collection.

The adapter now records one complete outcome in its finalization path. Typed schema checks precede health classification. A protocol-invalid reply remains unavailable/uncertain; it cannot confirm rejection or mint a new reservation. Existing explicit status-based 400 validation and reserve 404 not-found semantics remain compatible. Valid typed business denials retain the reset policy.

The strengthened final tests require five invalid replies to open, no sixth/seventh HTTP request, one invalid half-open probe to reopen, and identical serialized reservation identity for all sent requests. Additional tests exercise valid conflict reset and complete required reconciliation fields. Final totals belong to the final gate logs, not this initial focused-run count.
