#!/usr/bin/env bash
# TỚI pilot backup: every service-owned PostgreSQL database, global roles,
# Caddy state, RabbitMQ definitions and the deployment config.
#
# Usage:
#   sudo bash scripts/deploy/backup.sh
#   BACKUP_DIR=/mnt/backup bash scripts/deploy/backup.sh
#
# The archive contains PII and secrets (the env file). It is written mode 0600.
# For offsite copies encrypt it with `BACKUP_GPG_RECIPIENT` or copy the encrypted
# file to Oracle Object Storage / an external disk. Retention is local only.
#
# Restore/drill: scripts/deploy/restore.sh --backup <archive>
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "$SCRIPT_DIR/../.." && pwd)"
ENV_FILE="${TOI_ENV_FILE:-$REPO_ROOT/deploy/prod/.env.prod}"
COMPOSE_FILE="$REPO_ROOT/deploy/prod/compose.yaml"
PROJECT_NAME="${COMPOSE_PROJECT_NAME:-toi-prod}"

log()  { printf '==> %s\n' "$*"; }
warn() { printf 'WARN: %s\n' "$*" >&2; }
die()  { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

[[ -f "$ENV_FILE" ]] || die "env file not found: $ENV_FILE"
[[ -f "$COMPOSE_FILE" ]] || die "compose file not found: $COMPOSE_FILE"

env_get() {
  awk -F= -v k="$1" '$1==k {sub(/^[^=]*=/, ""); print; exit}' "$ENV_FILE" \
    | sed -e 's/^"//' -e 's/"$//' -e "s/^'//" -e "s/'$//"
}

BACKUP_DIR="${BACKUP_DIR:-$(env_get BACKUP_DIR)}"
BACKUP_DIR="${BACKUP_DIR:-/opt/toi/backups}"
RETENTION_DAYS="${BACKUP_RETENTION_DAYS:-$(env_get BACKUP_RETENTION_DAYS)}"
RETENTION_DAYS="${RETENTION_DAYS:-14}"
WEEKLY_KEEP="${BACKUP_WEEKLY_KEEP:-$(env_get BACKUP_WEEKLY_KEEP)}"
WEEKLY_KEEP="${WEEKLY_KEEP:-8}"
GPG_RECIPIENT="${BACKUP_GPG_RECIPIENT:-$(env_get BACKUP_GPG_RECIPIENT)}"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
WORK="$(mktemp -d "${TMPDIR:-/tmp}/toi-backup-XXXXXX")"
ARCHIVE="$BACKUP_DIR/daily/toi-$STAMP.tar.gz"

cleanup() { rm -rf -- "$WORK"; }
trap cleanup EXIT

compose() {
  docker compose --env-file "$ENV_FILE" -f "$COMPOSE_FILE" "$@"
}

command -v docker >/dev/null 2>&1 || die "docker is required"
compose ps -q postgres 2>/dev/null | grep -q . || die "postgres is not running in project $PROJECT_NAME"

install -d -m 0750 "$BACKUP_DIR" "$BACKUP_DIR/daily" "$BACKUP_DIR/weekly"

log "Dumping PostgreSQL globals and databases"
compose exec -T postgres pg_dumpall -U postgres --globals-only > "$WORK/globals.sql"
[[ -s "$WORK/globals.sql" ]] || die "globals dump is empty"

DBS=(
  "${POSTGRES_DB_IDENTITY:-$(env_get POSTGRES_DB_IDENTITY)}"
  "${POSTGRES_DB_DRIVER:-$(env_get POSTGRES_DB_DRIVER)}"
  "${POSTGRES_DB_TRIP:-$(env_get POSTGRES_DB_TRIP)}"
  "${POSTGRES_DB_MATCHING:-$(env_get POSTGRES_DB_MATCHING)}"
  "${POSTGRES_DB_PAYMENT:-$(env_get POSTGRES_DB_PAYMENT)}"
  "${POSTGRES_DB_NOTIFICATION:-$(env_get POSTGRES_DB_NOTIFICATION)}"
)
# Fill defaults if the env file omitted the names.
DEFAULTS=(identity_db driver_db trip_db matching_db payment_db notification_db)
for i in "${!DBS[@]}"; do
  [[ -n "${DBS[$i]}" ]] || DBS[$i]="${DEFAULTS[$i]}"
done
for db in "${DBS[@]}"; do
  [[ "$db" =~ ^[A-Za-z0-9_]+$ ]] || die "unsafe database name: $db"
  log "  pg_dump $db"
  compose exec -T postgres pg_dump -U postgres -Fc -d "$db" > "$WORK/$db.dump"
  [[ -s "$WORK/$db.dump" ]] || die "dump for $db is empty"
done

log "Saving deployment config"
install -d -m 0700 "$WORK/config"
cp "$COMPOSE_FILE" "$WORK/config/compose.yaml"
cp "$REPO_ROOT/deploy/prod/Caddyfile" "$WORK/config/Caddyfile"
cp "$ENV_FILE" "$WORK/config/env.prod"
cp "$REPO_ROOT/infra/postgres/init/01-roles.sh" "$WORK/config/01-roles.sh"
chmod 600 "$WORK/config/env.prod"
compose ps > "$WORK/config/compose-ps.txt" 2>&1 || true
docker version > "$WORK/config/docker-version.txt" 2>&1 || true

VALHALLA_DIR="$(env_get VALHALLA_DATA_DIR)"
if [[ -n "$VALHALLA_DIR" && -f "$VALHALLA_DIR/config/valhalla.json" ]]; then
  cp "$VALHALLA_DIR/config/valhalla.json" "$WORK/config/valhalla.json"
fi

log "Saving Caddy certificate/state volume"
if docker volume inspect "${PROJECT_NAME}_caddydata" >/dev/null 2>&1; then
  docker run --rm \
    -v "${PROJECT_NAME}_caddydata:/data:ro" \
    -v "$WORK:/backup" \
    alpine:3.21 tar -C /data -czf /backup/caddy-data.tar.gz . >/dev/null
else
  warn "Caddy volume ${PROJECT_NAME}_caddydata not found; skipping"
fi

log "Exporting RabbitMQ definitions"
if compose exec -T rabbitmq true >/dev/null 2>&1; then
  compose exec -T rabbitmq rabbitmqctl export_definitions /tmp/toi-definitions.json >/dev/null
  if compose cp rabbitmq:/tmp/toi-definitions.json "$WORK/rabbitmq-definitions.json" >/dev/null 2>&1; then
    compose exec -T rabbitmq rm -f /tmp/toi-definitions.json >/dev/null 2>&1 || true
  else
    warn "could not copy RabbitMQ definitions"
  fi
else
  warn "rabbitmq is not running; skipping definitions"
fi

log "Writing manifest"
{
  echo "project=$PROJECT_NAME"
  echo "created_utc=$STAMP"
  echo "host=$(hostname)"
  echo "databases=${DBS[*]}"
  echo "compose_file=$COMPOSE_FILE"
  echo
  (cd "$WORK" && find . -type f ! -name SHA256SUMS -print0 | sort -z | xargs -0 sha256sum)
} > "$WORK/SHA256SUMS"

log "Creating archive"
tar --numeric-owner -C "$WORK" -czf "$ARCHIVE" .
chmod 600 "$ARCHIVE"

if [[ -n "$GPG_RECIPIENT" ]] && command -v gpg >/dev/null 2>&1; then
  log "Encrypting archive for $GPG_RECIPIENT"
  gpg --batch --yes --trust-model always --encrypt \
    --recipient "$GPG_RECIPIENT" --output "$ARCHIVE.gpg" "$ARCHIVE"
  chmod 600 "$ARCHIVE.gpg"
  rm -f "$ARCHIVE"
  ARCHIVE="$ARCHIVE.gpg"
fi

SIZE="$(du -h "$ARCHIVE" | cut -f1)"
log "Backup written: $ARCHIVE ($SIZE)"

# ---------------------------------------------------------------------------
# Retention: keep N daily archives; copy Sunday's archive into weekly/ and keep
# the newest WEEKLY_KEEP weekly files. Deleting only this project's namespaced
# files makes the script safe to run beside other backups.
# ---------------------------------------------------------------------------
if [[ "$(date -u +%u)" == "7" ]]; then
  cp -p "$ARCHIVE" "$BACKUP_DIR/weekly/toi-$STAMP.tar.gz"
fi
find "$BACKUP_DIR/daily" -maxdepth 1 -type f -name 'toi-*' -mtime +"$RETENTION_DAYS" -delete
find "$BACKUP_DIR/weekly" -maxdepth 1 -type f -name 'toi-*' -mtime +"$((WEEKLY_KEEP * 7))" -delete

# Optional offsite copy, documented but not enabled by default.
RCLONE_REMOTE="${BACKUP_RCLONE_REMOTE:-$(env_get BACKUP_RCLONE_REMOTE)}"
if [[ -n "$RCLONE_REMOTE" ]] && command -v rclone >/dev/null 2>&1; then
  log "Copying to rclone remote: $RCLONE_REMOTE"
  rclone copy "$ARCHIVE" "$RCLONE_REMOTE" || warn "rclone copy failed"
fi

echo "Run a restore drill: sudo bash scripts/deploy/restore.sh --backup $ARCHIVE"
