# Driver observability

`DriverTelemetry` instruments reservation, release and exact reservation queries;
runtime endpoints instrument acceptance and lifecycle operations. See the
[instrument definitions](../Application/DriverTelemetry.cs) for metric names and
bounded outcome/reason labels. Business identities belong only in permitted
backend traces and structured logs, never metric labels.

Observer callbacks use the shared [safe telemetry boundary](../../DriverMatchingRelay/SafeTelemetry.cs).
Activity start/stop, metric recording and logger failures cannot replace a
committed application result. Business exceptions and cancellation still propagate.
Reserve replay is labeled separately from a first reservation commit.

Never emit PINs, bearer tokens, payment secrets, raw payloads or precise location
streams. Production trace access and retention require deployment review.
