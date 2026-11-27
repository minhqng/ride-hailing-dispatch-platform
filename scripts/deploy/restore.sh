#!/usr/bin/env bash
# TỚI pilot restore and restore-drill.
#
# Default is a DRILL: a disposable postgres:18.6 container is created from the
# archive, every database is restored, table counts are checked, then the
# container and volume are removed. The production project is not touched.
#
# In-place restore is destructive and requires BOTH:
#   --in-place --confirm-production
# and typing RESTORE (or RESTORE_CONFIRM=YES in a non-interactive shell).
#
# Usage:
#   sudo bash scripts/deploy/restore.sh --backup /opt/toi/backups/daily/toi-...tar.gz
#   sudo bash scripts/deploy/restore.sh --backup ... --in-place --confirm-production
#
# Notes:
#   - The archive contains PII and secrets. Keep it mode 0600.
#   - Restore verifies SHA256SUMS before touching anything.
#   - Caddy state is restored only on request (--with-caddy); otherwise Caddy
#     re-issues certificates from Let's Encrypt (respect the 5/week limit for
#     the same identifier set).
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "$SCRIPT_DIR/../.." && pwd)"
ENV_FILE="${TOI_ENV_FILE:-$REPO_ROOT/deploy/prod/.env.prod}"
COMPOSE_FILE="$REPO_ROOT/deploy/prod/compose.yaml"
PROJECT_NAME="${COMPOSE_PROJECT_NAME:-toi-prod}"

log()  { printf '==> %s\n' "$*"; }
warn() { printf 'WARN: %s\n' "$*" >&2; }
die()  { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

usage() { sed -n '2,26p' "$0" | sed 's/^# \{0,1\}//'; }

BACKUP=""
MODE="drill"
CONFIRMED=0
WITH_CADDY=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --backup) BACKUP="${2:?--backup needs a file}"; shift 2 ;;
    --in-place) MODE="in-place"; shift ;;
    --confirm-production) CONFIRMED=1; shift ;;
    --with-caddy) WITH_CADDY=1; shift ;;
    -h|--help) usage; exit 0 ;;
    *) die "unknown argument: $1" ;;
  esac
done

[[ -n "$BACKUP" ]] || { usage >&2; exit 2; }
[[ -f "$BACKUP" ]] || die "backup not found: $BACKUP"
[[ -f "$ENV_FILE" ]] || die "env file not found: $ENV_FILE"
command -v docker >/dev/null 2>&1 || die "docker is required"

if [[ "$MODE" == "in-place" ]]; then
  [[ "$CONFIRMED" -eq 1 ]] || die "in-place restore requires --confirm-production"
  if [[ -t 0 ]]; then
    read -rp "This will DROP and recreate every TỚI database. Type RESTORE to continue: " answer
    [[ "$answer" == "RESTORE" ]] || die "aborted"
  else
    [[ "${RESTORE_CONFIRM:-}" == "YES" ]] || die "set RESTORE_CONFIRM=YES for non-interactive in-place restore"
  fi
fi

env_get() {
  awk -F= -v k="$1" '$1==k {sub(/^[^=]*=/, ""); print; exit}' "$ENV_FILE" \
    | sed -e 's/^"//' -e 's/"$//' -e "s/^'//" -e "s/'$//"
}

WORK="$(mktemp -d "${TMPDIR:-/tmp}/toi-restore-XXXXXX")"
PG_VOLUME="toi-restore-pg-$$"
PG_NAME="toi-restore-$$"
cleanup() {
  if [[ "$MODE" == "drill" ]]; then
    docker rm -f "$PG_NAME" >/dev/null 2>&1 || true
    docker volume rm -f "$PG_VOLUME" >/dev/null 2>&1 || true
  fi
  rm -rf -- "$WORK"
}
trap cleanup EXIT

# ---------------------------------------------------------------------------
# Unpack + verify
# ---------------------------------------------------------------------------
INPUT="$BACKUP"
if [[ "$INPUT" == *.gpg ]]; then
  command -v gpg >/dev/null 2>&1 || die "gpg is required for an encrypted archive"
  log "Decrypting $INPUT"
  gpg --batch --yes --decrypt --output "$WORK/archive.tar.gz" "$INPUT"
  INPUT="$WORK/archive.tar.gz"
fi
[[ "$INPUT" == *.tar.gz || "$INPUT" == *.tgz ]] || die "expected .tar.gz or .tar.gz.gpg"

log "Extracting and verifying archive"
mkdir -p "$WORK/data"
tar -xzf "$INPUT" -C "$WORK/data"
if [[ -f "$WORK/data/SHA256SUMS" ]]; then
  (cd "$WORK/data" && sha256sum -c SHA256SUMS)
else
  warn "archive has no SHA256SUMS; continuing without checksum verification"
fi

shopt -s nullglob
DUMPS=("$WORK/data"/*.dump)
shopt -u nullglob
[[ ${#DUMPS[@]} -gt 0 ]] || die "archive contains no .dump files"

# Known owner mapping. Custom database names still restore; ownership falls back
# to postgres if the role is unknown.
declare -A OWNER=(
  [identity_db]=identity_app
  [driver_db]=driver_app
  [trip_db]=trip_app
  [matching_db]=matching_app
  [payment_db]=payment_app
  [notification_db]=notification_app
)
declare -A PW_KEY=(
  [identity_db]=IDENTITY_DB_PASSWORD
  [driver_db]=DRIVER_DB_PASSWORD
  [trip_db]=TRIP_DB_PASSWORD
  [matching_db]=MATCHING_DB_PASSWORD
  [payment_db]=PAYMENT_DB_PASSWORD
  [notification_db]=NOTIFICATION_DB_PASSWORD
)

pg_exec() { docker exec -i "$PG_NAME" "$@"; }

create_roles_and_dbs() {
  local db="$1" owner="${2:-postgres}" pwkey="${3:-}"
  local pw=""
  [[ -n "$pwkey" ]] && pw="$(env_get "$pwkey")"
  if [[ "$owner" != "postgres" && -n "$pw" ]]; then
    # Passwords are generated hex/base64 by the installer (no single quote).
    pg_exec psql -U postgres -v ON_ERROR_STOP=1 \
      -c "CREATE ROLE ${owner} LOGIN PASSWORD '${pw}';" >/dev/null 2>&1 || \
    pg_exec psql -U postgres -v ON_ERROR_STOP=1 \
      -c "ALTER ROLE ${owner} WITH LOGIN PASSWORD '${pw}';" >/dev/null
  fi
  pg_exec psql -U postgres -v ON_ERROR_STOP=1 -c "CREATE DATABASE ${db} OWNER ${owner};" >/dev/null
}

# ---------------------------------------------------------------------------
# Drill: disposable PostgreSQL
# ---------------------------------------------------------------------------
if [[ "$MODE" == "drill" ]]; then
  log "Starting disposable PostgreSQL ($PG_NAME)"
  docker volume create "$PG_VOLUME" >/dev/null
  docker run -d --name "$PG_NAME" \
    -e POSTGRES_PASSWORD="drill-only-$$" \
    -v "$PG_VOLUME:/var/lib/postgresql" \
    postgres:18.6 >/dev/null

  for _ in $(seq 1 60); do
    if docker exec "$PG_NAME" pg_isready -U postgres -d postgres >/dev/null 2>&1; then
      break
    fi
    sleep 1
  done
  docker exec "$PG_NAME" pg_isready -U postgres -d postgres >/dev/null || die "drill PostgreSQL did not start"
  log "Drill PostgreSQL is ready"
else
  log "In-place restore into project $PROJECT_NAME"
  compose() { docker compose --env-file "$ENV_FILE" -f "$COMPOSE_FILE" "$@"; }
  compose ps -q postgres | grep -q . || die "postgres is not running in project $PROJECT_NAME"
  PG_NAME="$(compose ps -q postgres)"
  log "Stopping application services (PostgreSQL stays up)"
  compose stop gateway trip driver matching payment identity notification >/dev/null
fi

# ---------------------------------------------------------------------------
# Restore each database
# ---------------------------------------------------------------------------
for dump in "${DUMPS[@]}"; do
  db="$(basename "$dump" .dump)"
  [[ "$db" =~ ^[A-Za-z0-9_]+$ ]] || die "unsafe database name in archive: $db"
  owner="${OWNER[$db]:-postgres}"
  pwkey="${PW_KEY[$db]:-}"

  log "Restoring $db (owner: $owner)"
  if [[ "$MODE" == "in-place" ]]; then
    pg_exec psql -U postgres -d postgres -v ON_ERROR_STOP=1 <<SQL
SELECT pg_terminate_backend(pid)
FROM pg_stat_activity
WHERE datname = '${db}' AND pid <> pg_backend_pid();
DROP DATABASE IF EXISTS ${db};
CREATE DATABASE ${db} OWNER ${owner};
SQL
  else
    create_roles_and_dbs "$db" "$owner" "$pwkey"
  fi

  pg_exec pg_restore -U postgres -d "$db" --clean --if-exists --exit-on-error < "$dump"

  TABLES="$(pg_exec psql -U postgres -d "$db" -tAc \
    "SELECT count(*) FROM information_schema.tables WHERE table_schema='public';" | tr -d '[:space:]')"
  [[ "$TABLES" =~ ^[0-9]+$ ]] || die "could not read table count for $db"
  [[ "$TABLES" -gt 0 ]] || die "restored $db has no public tables"
  log "  $db: $TABLES public tables"
done

if [[ "$WITH_CADDY" == "1" && -f "$WORK/data/caddy-data.tar.gz" ]]; then
  if [[ "$MODE" == "in-place" ]]; then
    log "Stopping Caddy before restoring its data volume"
    compose stop caddy >/dev/null
    log "Restoring Caddy data volume"
    docker run --rm \
      -v "${PROJECT_NAME}_caddydata:/data" \
      -v "$WORK/data:/backup:ro" \
      alpine:3.21 sh -c 'rm -rf /data/* && tar -C /data -xzf /backup/caddy-data.tar.gz'
  else
    warn "drill mode: Caddy volume not restored (rerun with --in-place --with-caddy)"
  fi
else
  [[ "$WITH_CADDY" == "1" ]] && warn "archive has no caddy-data.tar.gz"
fi

if [[ "$MODE" == "drill" ]]; then
  log "Restore drill succeeded. Production was not touched."
  log "The disposable container and volume will now be removed."
else
  log "Restarting services"
  compose up -d --wait --no-build
  log "In-place restore complete. Run scripts/deploy/healthcheck.sh."
fi
