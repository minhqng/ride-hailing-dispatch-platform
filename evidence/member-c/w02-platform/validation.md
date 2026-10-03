# Member C W2 platform foundation

## Scope

Implements the W2 bootstrap from `docs/05C-member-c-trust-closure-platform.md`:

- Compose health-based dependency ordering and restart policy for the local
  one-node profile.
- `.env.example` remains placeholder-only; local `.env` is gitignored.
- Versioned `MessageEnvelopeV1<TPayload>` with stable message/business lineage
  fields and validation.
- W3C `traceparent`/`tracestate` transport helper, separate from
  `correlationId`.
- Gateway OpenTelemetry ASP.NET Core/HTTP instrumentation and optional OTLP
  export to the Collector `obs` profile; `/dev/trace-sample` creates one span.
- Executable v1 topology roots for durable topic exchanges `ride.events.v1`
  and `ride.commands.v1`.
- Contract test project wired into CI.

## Validation

- Static review: solution includes both messaging projects; no deployable
  service references another deployable service.
- Messaging/container integration tests **not run locally**: repo's `global.json`
  requires SDK 10.0.100; host has no .NET SDK installed. Repository guidance
  requires the official .NET 10 container and forbids host SDK installation.
  Docker is unavailable on this machine, so CI is the executable validation
  path for this commit.
- `docker compose config --quiet` **not run**: Docker CLI is unavailable.
- Rabbit broker declaration smoke is intentionally deferred until a broker
  client/integration fixture is introduced; this week establishes the
  versioned topology contract only.

## Boundaries / follow-up

- This is one-node local bootstrap, not HA evidence.
- Exchange durability is not a publisher-confirm or message-persistence claim.
- No business queues, bindings, retry/DLQ, consumer ACK, dedup, or Outbox relay
  behavior is claimed by W2.
- Trace context supports trace correlation only; it is never recovery/business
  state.

## Review state

Implementation is on `feature/C-W02-platform-foundation` as an uncommitted
working-tree change, ready for review. No PR or commit has been created.
