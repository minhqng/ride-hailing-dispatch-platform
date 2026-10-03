CREATE TABLE IF NOT EXISTS payment_operations (
    id uuid PRIMARY KEY,
    operation_key text NOT NULL UNIQUE,
    trip_id uuid NOT NULL,
    operation_type text NOT NULL CHECK (operation_type IN ('Authorize', 'Capture', 'Void')),
    amount_minor bigint NOT NULL CHECK (amount_minor > 0),
    currency char(3) NOT NULL,
    authorization_operation_key text NULL,
    request_fingerprint text NOT NULL CHECK (length(request_fingerprint) = 64),
    state text NOT NULL CHECK (state IN (
        'NotStarted', 'Authorizing', 'Authorized', 'AuthFailed', 'Voided',
        'Capturing', 'Captured', 'CapturePending', 'RequiresReview')),
    provider_effect_id uuid NULL,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    CHECK (updated_at >= created_at)
);

CREATE INDEX IF NOT EXISTS ix_payment_operations_trip_id
    ON payment_operations (trip_id, created_at DESC);
