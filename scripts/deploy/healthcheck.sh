#!/usr/bin/env bash
# TỚI pilot healthcheck.
#
# Checks container health, every internal service, the public HTTPS edge,
# certificate expiry, disk headroom and backup freshness. Exit 0 only when no
# hard check failed.
#
# Usage:
#   bash scripts/deploy/healthcheck.sh
#   bash scripts/deploy/healthcheck.sh --quiet     # cron-friendly
#
# Optional: set UPTIME_KUMA_PUSH_URL in deploy/prod/.env.prod to push status to
# a self-hosted Uptime Kuma "Push" monitor.
set -euo pipefail
export LC_ALL=C

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "$SCRIPT_DIR/../.." && pwd)"
ENV_FILE="${TOI_ENV_FILE:-$REPO_ROOT/deploy/prod/.env.prod}"
COMPOSE_FILE="$REPO_ROOT/deploy/prod/compose.yaml"
QUIET=0
[[ "${1:-}" == "--quiet" ]] && QUIET=1

FAIL=0
WARN=0

ok()   { [[ "$QUIET" -eq 1 ]] || printf 'OK   %s\n' "$*"; }
warn() { WARN=$((WARN + 1)); printf 'WARN %s\n' "$*" >&2; }
bad()  { FAIL=$((FAIL + 1)); printf 'FAIL %s\n' "$*" >&2; }

[[ -f "$ENV_FILE" ]] || { printf 'FAIL env file missing: %s\n' "$ENV_FILE" >&2; exit 1; }
[[ -f "$COMPOSE_FILE" ]] || { printf 'FAIL compose file missing: %s\n' "$COMPOSE_FILE" >&2; exit 1; }
command -v docker >/dev/null 2>&1 || { printf 'FAIL docker missing\n' >&2; exit 1; }

env_get() {
  awk -F= -v k="$1" '$1==k {sub(/^[^=]*=/, ""); print; exit}' "$ENV_FILE" \
    | sed -e 's/^"//' -e 's/"$//' -e "s/^'//" -e "s/'$//"
}

compose() { docker compose --env-file "$ENV_FILE" -f "$COMPOSE_FILE" "$@"; }
TOI_DOMAIN="$(env_get TOI_DOMAIN)"
BACKUP_DIR="$(env_get BACKUP_DIR)"
BACKUP_DIR="${BACKUP_DIR:-/opt/toi/backups}"

SERVICES=(postgres redis rabbitmq gateway trip driver matching payment identity notification valhalla caddy)

# ---------------------------------------------------------------------------
# Container state + Docker healthchecks
# ---------------------------------------------------------------------------
for svc in "${SERVICES[@]}"; do
  id="$(compose ps -q "$svc" 2>/dev/null || true)"
  if [[ -z "$id" ]]; then
    bad "$svc: no container (project toi-prod)"
    continue
  fi
  state="$(docker inspect -f '{{.State.Status}}' "$id" 2>/dev/null || echo unknown)"
  health="$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "$id" 2>/dev/null || echo unknown)"
  if [[ "$state" != "running" ]]; then
    bad "$svc: state=$state"
  elif [[ "$health" != "healthy" && "$health" != "none" ]]; then
    bad "$svc: health=$health"
  else
    ok "$svc: $state/$health"
  fi
  restarts="$(docker inspect -f '{{.RestartCount}}' "$id" 2>/dev/null || echo 0)"
  if [[ "$restarts" =~ ^[0-9]+$ && "$restarts" -gt 5 ]]; then
    warn "$svc: restart count is $restarts"
  fi
done

# ---------------------------------------------------------------------------
# Internal service probes (no host ports)
# ---------------------------------------------------------------------------
if compose ps -q postgres >/dev/null 2>&1; then
  if compose exec -T postgres pg_isready -U postgres -d postgres >/dev/null 2>&1; then
    ok "postgres: accepts connections"
  else
    bad "postgres: pg_isready failed"
  fi
  if compose exec -T postgres psql -U postgres -d postgres -tAc 'SELECT 1' >/dev/null 2>&1; then
    ok "postgres: query works"
  else
    bad "postgres: SELECT 1 failed"
  fi
fi

if compose exec -T redis redis-cli ping 2>/dev/null | grep -q PONG; then
  ok "redis: PONG"
else
  bad "redis: no PONG"
fi

if compose exec -T rabbitmq rabbitmq-diagnostics -q ping >/dev/null 2>&1; then
  ok "rabbitmq: diagnostics ping"
else
  bad "rabbitmq: diagnostics ping failed"
fi

for svc in gateway trip driver matching payment identity; do
  if compose exec -T "$svc" curl --fail --silent --show-error --max-time 5 \
      http://localhost:8080/health/ready >/dev/null 2>&1; then
    ok "$svc: /health/ready"
  else
    bad "$svc: /health/ready failed"
  fi
done

if compose exec -T notification curl --fail --silent --show-error --max-time 5 \
    http://localhost:8080/health/live >/dev/null 2>&1; then
  ok "notification: /health/live"
else
  bad "notification: /health/live failed"
fi

if compose exec -T valhalla bash -c '</dev/tcp/127.0.0.1/8002' >/dev/null 2>&1; then
  ok "valhalla: 8002 accepts TCP"
else
  bad "valhalla: 8002 is not accepting TCP"
fi

# ---------------------------------------------------------------------------
# Public edge + certificate
# ---------------------------------------------------------------------------
if [[ -n "$TOI_DOMAIN" ]]; then
  if curl -fsS --max-time 15 "https://${TOI_DOMAIN}/health/ready" >/dev/null 2>&1; then
    ok "public: https://${TOI_DOMAIN}/health/ready"
  else
    bad "public: https://${TOI_DOMAIN}/health/ready failed"
  fi

  if command -v openssl >/dev/null 2>&1; then
    end_date="$(echo | timeout 10 openssl s_client -servername "$TOI_DOMAIN" -connect "${TOI_DOMAIN}:443" 2>/dev/null \
      | openssl x509 -noout -enddate 2>/dev/null | sed 's/^notAfter=//')"
    if [[ -n "$end_date" ]]; then
      end_epoch="$(date -d "$end_date" +%s 2>/dev/null || true)"
      now_epoch="$(date +%s)"
      if [[ -n "$end_epoch" ]]; then
        days=$(( (end_epoch - now_epoch) / 86400 ))
        if [[ "$days" -lt 3 ]]; then
          bad "TLS certificate expires in ${days} days"
        elif [[ "$days" -lt 14 ]]; then
          warn "TLS certificate expires in ${days} days"
        else
          ok "TLS certificate: ${days} days remaining"
        fi
      fi
    else
      warn "could not read TLS certificate expiry"
    fi
  fi
else
  warn "TOI_DOMAIN is empty; public edge not checked"
fi

# ---------------------------------------------------------------------------
# Host capacity and backup age
# ---------------------------------------------------------------------------
if command -v df >/dev/null 2>&1; then
  use="$(df -P / | awk 'NR==2 {gsub(/%/,"",$5); print $5}')"
  if [[ "$use" =~ ^[0-9]+$ ]]; then
    if [[ "$use" -ge 95 ]]; then
      bad "disk / is ${use}% full"
    elif [[ "$use" -ge 85 ]]; then
      warn "disk / is ${use}% full"
    else
      ok "disk /: ${use}% used"
    fi
  fi
fi

if command -v free >/dev/null 2>&1; then
  avail_mb="$(free -m | awk '/^Mem:/ {print $7}')"
  if [[ "$avail_mb" =~ ^[0-9]+$ && "$avail_mb" -lt 300 ]]; then
    warn "available memory is ${avail_mb} MB"
  fi
fi

if [[ -d "$BACKUP_DIR/daily" ]]; then
  latest="$(find "$BACKUP_DIR/daily" -maxdepth 1 -type f -name 'toi-*' -printf '%T@ %p\n' 2>/dev/null \
    | sort -nr | head -n1 | cut -d' ' -f2-)"
  if [[ -z "$latest" ]]; then
    warn "no backup archive in $BACKUP_DIR/daily"
  else
    age_h=$(( ( $(date +%s) - $(stat -c %Y "$latest") ) / 3600 ))
    if [[ "$age_h" -gt 48 ]]; then
      bad "latest backup is ${age_h}h old: $latest"
    elif [[ "$age_h" -gt 30 ]]; then
      warn "latest backup is ${age_h}h old: $latest"
    else
      ok "latest backup: ${age_h}h old"
    fi
  fi
else
  warn "backup directory missing: $BACKUP_DIR/daily"
fi

# ---------------------------------------------------------------------------
# Optional Uptime Kuma push
# ---------------------------------------------------------------------------
PUSH_URL="$(env_get UPTIME_KUMA_PUSH_URL)"
if [[ -n "$PUSH_URL" ]]; then
  if [[ "$FAIL" -eq 0 ]]; then
    curl -fsS --max-time 10 "${PUSH_URL}?status=up&msg=OK" >/dev/null 2>&1 || true
  else
    curl -fsS --max-time 10 "${PUSH_URL}?status=down&msg=healthcheck-failed" >/dev/null 2>&1 || true
  fi
fi

if [[ "$FAIL" -gt 0 ]]; then
  printf '\nRESULT: FAIL (%d hard failures, %d warnings)\n' "$FAIL" "$WARN" >&2
  exit 1
fi
printf '\nRESULT: OK (%d warnings)\n' "$WARN"
