# Notification W11

Authority: delivery only. PostgreSQL `notification_db` owns device registrations, inbox and delivery jobs.
No Trip, Driver or Payment connection is accepted. Default core Compose keeps registration/messaging
disabled; the opt-in `compose.notification.yaml` supplies the explicit dependencies.

## Device API

Enable Registration:Enabled with Auth:Issuer/Audience/SigningKey (same validated JWT convention as
C security baseline) and Notification-owned DB. PUT /notifications/installations/{installationId}
accepts {"token":"..."}; DELETE deactivates the caller's installation. Rider/Driver subject is taken
from the validated JWT, never request JSON. An active installation cannot be reassigned by another
account. Logout deactivates it before another account registers. Tokens are not user identities.
Repeated PUT updates the token and timestamp; never return/log token values. Serve behind the trusted
HTTPS gateway in deployment; the local override publishes loopback only.

## Durable intake and delivery

Trusted producers send `NotificationRequested` v1 on ride.commands.v1 / notification.requested.
Queue: notification.commands.v1. Envelope messageId equals payload notificationId; aggregateId equals
resourceId. Payload: notificationId, accountId, resourceType (Trip/Payment), resourceId (UUID),
eventType (TripChanged/PaymentChanged). Unknown payload fields are rejected. Producers must resolve
the owning account from their authority, never accept arbitrary account routing from an app.

Inbox identity + per-installation jobs commit before ACK. Duplicate signals cannot fan out twice.
The sender polls durable jobs, locks one row with SKIP LOCKED, resolves the current active token and
has a ten-second send deadline. Four attempts maximum, thirty seconds apart; failures remain visible
as PermanentFailure jobs. Operator redrive must reuse notification identity after fixing the cause.
No active device at intake means no delivery job; canonical app refetch is the recovery mechanism.

FCM payload contains ONLY eventType/resourceType/resourceId/notificationId. No business status, account,
fare, driver assignment or PIN. The HTTP v1 adapter gets OAuth through `IFcmAccessTokenProvider`.
Preferred: `Fcm:ServiceAccountFile` (`FCM_SERVICE_ACCOUNT_FILE`) reads a Google service-account JSON
from the secret mount, signs an RS256 assertion, exchanges it for a Firebase-messaging-scope access
token, and caches it until 60 seconds before expiry; the file is re-read on every refresh. Fallback:
the externally rotated `Fcm:AccessTokenFile` is read on every send. The Compose override mounts
FCM_SECRET_DIRECTORY as a directory; rotate files atomically (a single-file bind mount would retain
the old inode). Never put credentials in app config or this repository.
UNREGISTERED deactivates only the exact token used; concurrent refresh remains active. Auth/rate/server
errors retry; INVALID_ARGUMENT alone is not interpreted as proof the token is invalid.
Missing/invalid credential files are retryable failures and never result in an unauthenticated send;
the durable job keeps its bounded retry policy and caller cancellation still propagates. Invalid
project configuration remains an error. Token and private-key values are never logged.

A crash after FCM accepted but before the local delivered marker can resend a SIGNAL. This is
at-least-once delivery, not exactly-once FCM. Android must dedup presentation if needed and refetch the
canonical resource. Existing Rider ResourceInvalidated accepts only the current trip id; D's actual
Firebase/deeplink entry point is a separate dependency requiring joint review.

References: https://firebase.google.com/docs/cloud-messaging/send/v1-api
https://firebase.google.com/docs/cloud-messaging/error-codes

## Faults / evidence

FaultPointProvider is disabled by default; only explicit Testing/Demo injection can arm one-shot named
barriers, each with deadline/cancellation. There is no HTTP/config endpoint enabling it in production.
Points cover consumer commit-before-ACK, publisher-before-send, outbox-confirm-before-sent,
Payment-effect-before-response and notification-before-send. `scripts/test/collect-c-evidence.py`
collects identifiers/assertion names/artifact paths, not payloads or tokens.

Tests use real PostgreSQL and isolated sender doubles for FCM failure/token/privacy proofs, plus the
real authenticated registration HTTP host. This does not claim a live Firebase delivery to a device.
