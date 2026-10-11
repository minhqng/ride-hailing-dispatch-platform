CREATE TABLE IF NOT EXISTS notification_deliveries (
    notification_id text PRIMARY KEY,
    resource_id text NOT NULL,
    event_type text NOT NULL,
    state text NOT NULL CHECK (state IN ('Pending', 'Delivered', 'RetryableFailure', 'PermanentFailure')),
    attempt_count integer NOT NULL CHECK (attempt_count >= 0),
    updated_at timestamptz NOT NULL
);
