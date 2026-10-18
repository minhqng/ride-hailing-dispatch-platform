# C W11 verification scope

Run the Notification.Tests, PaymentInboxTests, PaymentOutboxTests and Messaging.Tests suites in the
official .NET SDK 10.0 container. Use real PostgreSQL/RabbitMQ fixtures; repeat crash barriers without
sleep-based race assumptions. FCM protocol tests replace only the external HTTP server.

Coverage: authenticated registration and account isolation; token refresh; durable dedup/fanout;
invalid-token conditional deactivation; no cross-account sends after logout; bounded retry/restart;
fault before send; non-superuser Notification credentials denied access to business databases;
FCM failure leaves foreign sentinel state unchanged; minimal data payload; rotated OAuth token reads.

Do not mark the entire W11 exit accepted yet: no Firebase project/token or device delivery proof is
provided in this workspace, and D's Firebase/deeplink intake remains a joint integration prerequisite.
A/B human peer review is not replaced by automated tests. The core profile is deliberately opt-in
for live delivery so it cannot accidentally send notifications while ordinary tests run.

Auditors should receive SELECT on non-secret job/inbox metadata only in notification_db, never token
columns or UPDATE rights. Tests use owner credentials for setup; no auditor writes or production
fault endpoint are introduced. Evidence collector reads local artifacts and Git metadata only.

User scope on 2026-10-18: complete code and local verification first; no Firebase project/device is available.
Live FCM/device delivery is explicitly deferred, not a failed local acceptance test.

`notification_delivery_audit` exposes outcome/attempt metadata only. A real restricted-role test proves
SELECT works while token reads and UPDATE are denied. Deployment grants SELECT on this view only.
