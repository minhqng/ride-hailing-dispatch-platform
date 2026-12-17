# Notification worker

Delivers push notifications through Firebase Cloud Messaging. Owns device
registrations, the notification inbox and delivery jobs; it has no access to
Trip, Driver or Payment data.

- **Database:** `notification_db` (role `notification_app`). Schema:
  [notification-schema.sql](notification-schema.sql).
- **Messaging:** consumes `NotificationRequested` v1 from
  `notification.commands.v1` (published by Trip through its outbox).

## Device registration

With `Registration:Enabled=true`:

- `PUT /notifications/installations/{installationId}` with `{"token":"..."}`
  registers or refreshes the caller's FCM token.
- `DELETE /notifications/installations/{installationId}` deactivates it (the
  app calls this on logout).

The account comes from the validated JWT (`Auth:Issuer/Audience/SigningKey`),
never from the body. An active installation cannot be taken over by another
account. Token values are never returned or logged.

## Delivery

1. Intake stores the notification and one job per active installation before
   acknowledging the message; duplicates do not fan out twice. No active device
   means no job (the app recovers by refetching).
2. The sender claims one job at a time (`SKIP LOCKED`), sends with a 10 s
   deadline and retries up to 4 attempts, 30 s apart; after that the job stays
   as `PermanentFailure`.
3. `UNREGISTERED` deactivates only the exact token used.

The FCM data payload carries only `eventType` (`TripChanged` / `PaymentChanged`),
`resourceType`, `resourceId` and `notificationId`: no status, fare, assignment or
PIN. The app shows a generic message and refetches the resource. Delivery is
at-least-once.

## Configuration

| Key | Notes |
|---|---|
| `Database:Host/Name/Username/Password` | Own database only |
| `Messaging:Enabled` + `Messaging:*` | Intake consumer |
| `Registration:Enabled`, `Auth:*` | Device API |
| `Fcm:ProjectId` | Firebase project |
| `Fcm:ServiceAccountFile` | Preferred: service-account JSON on a read-only secret mount; the worker mints and caches its OAuth token |
| `Fcm:AccessTokenFile` | Fallback: externally rotated access token, read on every send |

Locally, `compose.notification.yaml` enables registration and FCM and mounts
`FCM_SECRET_DIRECTORY`. Mount a directory (not a single file) so atomic
rotation works. The schema is created automatically only in
Development/Testing; apply `notification-schema.sql` in Production. Health:
`/health/live` plus a heartbeat file used by the container healthcheck.

Tests: `backend/tests/Notification.Tests` (real PostgreSQL, FCM sender doubles).
