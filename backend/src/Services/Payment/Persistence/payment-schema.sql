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
    provider_error_code text NULL,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    CHECK (updated_at >= created_at)
);

CREATE INDEX IF NOT EXISTS ix_payment_operations_trip_id
    ON payment_operations (trip_id, created_at DESC);

-- Idempotent upgrade for development databases created before this column.
ALTER TABLE payment_operations ADD COLUMN IF NOT EXISTS provider_error_code text NULL;
UPDATE payment_operations SET provider_error_code = 'PROVIDER_DECLINED'
WHERE state IN ('AuthFailed', 'RequiresReview') AND provider_error_code IS NULL;

CREATE TABLE IF NOT EXISTS payment_events (
    message_id uuid PRIMARY KEY,
    operation_id uuid NOT NULL REFERENCES payment_operations(id),
    message_type text NOT NULL,
    payload jsonb NOT NULL,
    created_at timestamptz NOT NULL
);

-- Earlier simulator rows represent at least one completed provider attempt.
-- Historical retry counts were not recorded; exact counts begin with this upgrade.
ALTER TABLE payment_operations ADD COLUMN IF NOT EXISTS attempt_count integer NOT NULL DEFAULT 0 CHECK (attempt_count >= 0);
UPDATE payment_operations SET attempt_count = 1
WHERE attempt_count = 0 AND (state <> 'NotStarted' OR provider_error_code IS NOT NULL);

-- Service-local inbox. Receipt, operation and staged result share one transaction.
CREATE TABLE IF NOT EXISTS processed_messages (
    consumer text NOT NULL,
    message_id uuid NOT NULL,
    fingerprint text NOT NULL,
    operation_key text NOT NULL REFERENCES payment_operations(operation_key),
    correlation_id text NOT NULL,
    causation_id text NULL,
    committed_at timestamptz NOT NULL,
    PRIMARY KEY (consumer, message_id)
);

-- Additive, idempotent outbox upgrade. Existing staged events become eligible.
ALTER TABLE payment_events ADD COLUMN IF NOT EXISTS sent_at timestamptz NULL;
ALTER TABLE payment_events ADD COLUMN IF NOT EXISTS publish_attempts integer NOT NULL DEFAULT 0;
ALTER TABLE payment_events ADD COLUMN IF NOT EXISTS next_attempt_at timestamptz NOT NULL DEFAULT now();
ALTER TABLE payment_events ADD COLUMN IF NOT EXISTS correlation_id text NULL;
ALTER TABLE payment_events ADD COLUMN IF NOT EXISTS causation_id text NULL;
ALTER TABLE payment_events ADD COLUMN IF NOT EXISTS trace_parent text NULL;
ALTER TABLE payment_events ADD COLUMN IF NOT EXISTS trace_state text NULL;
CREATE INDEX IF NOT EXISTS ix_payment_events_pending ON payment_events(next_attempt_at,created_at) WHERE sent_at IS NULL;
