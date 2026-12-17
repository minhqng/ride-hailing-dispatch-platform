# `:domain`

Pure Kotlin/JVM module: models, repository ports, use cases and policies shared
by the other modules (`auth`, `trip`, `driver`, `location`, `map`, `chat`,
`membership`, `recovery`, `error`).

- Depends on the Kotlin standard library and coroutines only.
- No Android SDK, Compose, HTTP, database, map, Firebase or DI framework types.
- Errors are modelled as `AppError` plus a `RetryDirective`; callers never parse
  exception messages.

```bash
./gradlew :domain:test
```
