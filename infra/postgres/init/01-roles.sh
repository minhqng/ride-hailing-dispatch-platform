#!/bin/bash
# Foundation roles + logical databases ONLY. No business schemas or tables.
# All six P0 stateful services own their database, including Notification
# (delivery-attempt status + consumer dedup record must commit atomically
# with ACK; see docs/02 §11-12, docs/05C W4/W9).
# All secrets arrive via environment (see .env.example); this file is safe to commit.
set -euo pipefail

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" \
  -v identity_pw="$IDENTITY_DB_PASSWORD" \
  -v driver_pw="$DRIVER_DB_PASSWORD" \
  -v trip_pw="$TRIP_DB_PASSWORD" \
  -v matching_pw="$MATCHING_DB_PASSWORD" \
  -v payment_pw="$PAYMENT_DB_PASSWORD" \
  -v notification_pw="$NOTIFICATION_DB_PASSWORD" <<'EOSQL'
REVOKE CONNECT ON DATABASE postgres FROM PUBLIC;

CREATE ROLE identity_app     LOGIN PASSWORD :'identity_pw';
CREATE ROLE driver_app       LOGIN PASSWORD :'driver_pw';
CREATE ROLE trip_app         LOGIN PASSWORD :'trip_pw';
CREATE ROLE matching_app     LOGIN PASSWORD :'matching_pw';
CREATE ROLE payment_app      LOGIN PASSWORD :'payment_pw';
CREATE ROLE notification_app LOGIN PASSWORD :'notification_pw';

CREATE DATABASE identity_db     OWNER identity_app;
CREATE DATABASE driver_db       OWNER driver_app;
CREATE DATABASE trip_db         OWNER trip_app;
CREATE DATABASE matching_db     OWNER matching_app;
CREATE DATABASE payment_db      OWNER payment_app;
CREATE DATABASE notification_db OWNER notification_app;

REVOKE CONNECT ON DATABASE identity_db     FROM PUBLIC;
REVOKE CONNECT ON DATABASE driver_db       FROM PUBLIC;
REVOKE CONNECT ON DATABASE trip_db         FROM PUBLIC;
REVOKE CONNECT ON DATABASE matching_db     FROM PUBLIC;
REVOKE CONNECT ON DATABASE payment_db      FROM PUBLIC;
REVOKE CONNECT ON DATABASE notification_db FROM PUBLIC;

GRANT CONNECT ON DATABASE identity_db     TO identity_app;
GRANT CONNECT ON DATABASE driver_db       TO driver_app;
GRANT CONNECT ON DATABASE trip_db         TO trip_app;
GRANT CONNECT ON DATABASE matching_db     TO matching_app;
GRANT CONNECT ON DATABASE payment_db      TO payment_app;
GRANT CONNECT ON DATABASE notification_db TO notification_app;
EOSQL

for db in identity_db driver_db trip_db matching_db payment_db notification_db; do
  psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$db" \
    -c "REVOKE CREATE ON SCHEMA public FROM PUBLIC;"
done
