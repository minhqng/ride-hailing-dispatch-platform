# Notification

Authority: Delivery side effect only (FCM send later). No HTTP port by design; no business authority.

Database: notification_db (delivery-attempt status + consumer dedup record; tables arrive with Member C).

Dependencies: BuildingBlocks only; never another deployable service.

Owner: C. Deferred: FCM adapter, dedup persistence (only if docs require).
