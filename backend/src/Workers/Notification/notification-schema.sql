CREATE TABLE IF NOT EXISTS notification_deliveries (
    notification_id text PRIMARY KEY,
    resource_id text NOT NULL,
    event_type text NOT NULL,
    state text NOT NULL CHECK (state IN ('Pending', 'Delivered', 'RetryableFailure', 'PermanentFailure')),
    attempt_count integer NOT NULL CHECK (attempt_count >= 0),
    updated_at timestamptz NOT NULL
);

CREATE TABLE IF NOT EXISTS device_registrations (
    installation_id uuid PRIMARY KEY,
    account_id text NOT NULL,
    token text NOT NULL,
    active boolean NOT NULL DEFAULT true,
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS ix_active_registration_token ON device_registrations(token) WHERE active;
CREATE TABLE IF NOT EXISTS notification_inbox (
    notification_id uuid PRIMARY KEY,
    fingerprint text NOT NULL,
    committed_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS notification_jobs (
    notification_id uuid NOT NULL REFERENCES notification_inbox(notification_id),
    installation_id uuid NOT NULL REFERENCES device_registrations(installation_id),
    account_id text NOT NULL,
    resource_type text NOT NULL,
    resource_id text NOT NULL,
    event_type text NOT NULL,
    state text NOT NULL DEFAULT 'Pending' CHECK (state IN ('Pending','Delivered','PermanentFailure')),
    attempts integer NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(notification_id,installation_id)
);
CREATE INDEX IF NOT EXISTS ix_notification_jobs_pending ON notification_jobs(next_attempt_at) WHERE state='Pending';

-- Safe read-only auditor surface. Deployment grants SELECT on this view only.
CREATE OR REPLACE VIEW notification_delivery_audit AS
SELECT notification_id, installation_id, state, attempts, next_attempt_at, updated_at
FROM notification_jobs;
