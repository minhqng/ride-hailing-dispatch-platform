#!/usr/bin/env bash
# TỚI zero-cost pilot installer for Oracle Cloud Always Free (Ubuntu ARM/x86).
#
# Run this ON the fresh Ubuntu VM, from a checkout of this repository:
#   sudo bash scripts/deploy/install-oracle-free.sh
#
# It is idempotent: existing secrets, certificates and Valhalla tiles are kept.
# It does not create the Oracle VM or change OCI Security Lists; complete the
# console steps in docs/DEPLOY-ZERO-COST.md first (Always Free A1, 2 OCPU /
# 12 GB, Ubuntu 24.04, 100 GB boot volume, public IPv4, SSH key).
#
# What it does:
#   - installs Docker Engine + Compose plugin, swap, cron and firewall tools;
#   - creates /opt/toi directories and deploy/prod/.env.prod with fresh secrets;
#   - generates a pilot CA + internal TLS certificate (SAN DNS:tls);
#   - builds Valhalla tiles from the Geofabrik Vietnam extract;
#   - writes and starts a systemd unit for the `toi-prod` Compose project;
#   - installs DuckDNS, backup and healthcheck cron jobs.
#
# It never prints secrets and never touches the local developer Compose project.
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "$SCRIPT_DIR/../.." && pwd)"
ENV_FILE="${TOI_ENV_FILE:-$REPO_ROOT/deploy/prod/.env.prod}"
EXAMPLE_ENV="$REPO_ROOT/deploy/prod/.env.prod.example"
COMPOSE_FILE="$REPO_ROOT/deploy/prod/compose.yaml"
SERVICE_NAME="toi-prod"
TOI_ROOT="/opt/toi"
SKIP_VALHALLA="${SKIP_VALHALLA:-0}"

log()  { printf '\n==> %s\n' "$*"; }
warn() { printf 'WARN: %s\n' "$*" >&2; }
die()  { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

usage() {
  cat <<'USAGE'
Usage: sudo bash scripts/deploy/install-oracle-free.sh [--skip-valhalla]

Environment overrides:
  TOI_DOMAIN=toi-pilot.duckdns.org   DuckDNS hostname (prompted if omitted)
  ACME_EMAIL=ops@example.com         Let's Encrypt contact (prompted if omitted)
  DUCKDNS_TOKEN=...                  DuckDNS token (optional; enables cron update)
  TOI_ENV_FILE=/path/.env.prod       Alternate env file
  SKIP_VALHALLA=1                    Reuse existing tiles; fail if missing

Prerequisites: Ubuntu 24.04 (ARM or x86), root/sudo, public IPv4, OCI Security
List ingress 80/443 from 0.0.0.0/0, and the repository checked out on the VM.
USAGE
}

[[ "${1:-}" == "-h" || "${1:-}" == "--help" ]] && { usage; exit 0; }
[[ "${1:-}" == "--skip-valhalla" ]] && SKIP_VALHALLA=1

[[ $EUID -eq 0 ]] || die "run as root: sudo bash $0"
[[ -f "$COMPOSE_FILE" ]] || die "missing $COMPOSE_FILE; run from the repository"
[[ -f "$EXAMPLE_ENV" ]] || die "missing $EXAMPLE_ENV"

# ---------------------------------------------------------------------------
# 0. Host sanity
# ---------------------------------------------------------------------------
if [[ -r /etc/os-release ]]; then
  . /etc/os-release
  [[ "${ID:-}" == "ubuntu" ]] || warn "tested on Ubuntu; detected ${ID:-unknown}"
else
  warn "cannot read /etc/os-release"
fi

ARCH="$(dpkg --print-architecture 2>/dev/null || uname -m)"
log "Host architecture: $ARCH"
if [[ "$ARCH" == "arm64" ]]; then
  warn "Ampere A1: Always Free currently provides 2 OCPU / 12 GB total (1,500 OCPU-hours + 9,000 GB-hours/month)."
fi

FREE_KB="$(df -Pk / | awk 'NR==2 {print $4}')"
if [[ -n "$FREE_KB" && "$FREE_KB" -lt 40000000 ]]; then
  warn "less than ~40 GB free on /; Docker images, PostgreSQL and Valhalla need room."
  warn "Grow the boot volume to ~100 GB (within the 200 GB Always Free block limit) before continuing."
fi

# ---------------------------------------------------------------------------
# 1. Packages + Docker
# ---------------------------------------------------------------------------
export DEBIAN_FRONTEND=noninteractive
log "Installing base packages"
apt-get update -y
apt-get install -y --no-install-recommends \
  ca-certificates curl git gnupg jq openssl python3 cron \
  iptables iptables-persistent netfilter-persistent rsync

if ! command -v docker >/dev/null 2>&1; then
  log "Installing Docker Engine and Compose plugin"
  install -m 0755 -d /etc/apt/keyrings
  curl -fsSL https://download.docker.com/linux/ubuntu/gpg \
    -o /etc/apt/keyrings/docker.asc
  chmod a+r /etc/apt/keyrings/docker.asc
  . /etc/os-release
  echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu ${VERSION_CODENAME} stable" \
    > /etc/apt/sources.list.d/docker.list
  apt-get update -y
  apt-get install -y docker-ce docker-ce-cli containerd.io \
    docker-buildx-plugin docker-compose-plugin
else
  log "Docker already installed: $(docker --version)"
fi
systemctl enable --now docker

if ! docker compose version >/dev/null 2>&1; then
  die "docker compose plugin is unavailable; install docker-compose-plugin"
fi

# Swap protects the 12 GB A1 from OOM during image builds and Valhalla tiles.
if ! swapon --show | grep -q .; then
  log "Creating 4 GB swap file"
  if ! fallocate -l 4G /swapfile 2>/dev/null; then
    dd if=/dev/zero of=/swapfile bs=1M count=4096 status=progress
  fi
  chmod 600 /swapfile
  mkswap /swapfile >/dev/null
  swapon /swapfile
  grep -q '^/swapfile ' /etc/fstab || echo '/swapfile none swap sw 0 0' >> /etc/fstab
else
  log "Swap already configured"
fi

# ---------------------------------------------------------------------------
# 2. Directories and environment
# ---------------------------------------------------------------------------
log "Creating $TOI_ROOT"
install -d -m 0755 "$TOI_ROOT"
install -d -m 0700 "$TOI_ROOT/pki"
install -d -m 0755 "$TOI_ROOT/certs" "$TOI_ROOT/certs/trust" "$TOI_ROOT/certs/caddy"
install -d -m 0700 "$TOI_ROOT/secrets" "$TOI_ROOT/secrets/fcm"
install -d -m 0755 "$TOI_ROOT/valhalla" "$TOI_ROOT/valhalla/data"
install -d -m 0750 "$TOI_ROOT/backups" "$TOI_ROOT/backups/daily" "$TOI_ROOT/backups/weekly"
install -d -m 0755 "$TOI_ROOT/logs"

env_get() {
  local key="$1"
  [[ -f "$ENV_FILE" ]] || return 0
  awk -F= -v k="$key" '$1==k {sub(/^[^=]*=/, ""); print; exit}' "$ENV_FILE" \
    | sed -e 's/^"//' -e 's/"$//' -e "s/^'//" -e "s/'$//"
}

set_env() {
  local key="$1" value="$2"
  python3 - "$ENV_FILE" "$key" "$value" <<'PY'
import os, sys
path, key, value = sys.argv[1], sys.argv[2], sys.argv[3]
lines = []
if os.path.exists(path):
    with open(path, "r", encoding="utf-8") as handle:
        lines = handle.readlines()
found = False
out = []
for line in lines:
    stripped = line.strip()
    if stripped and not stripped.startswith("#") and "=" in stripped:
        name = stripped.split("=", 1)[0].strip()
        if name == key:
            out.append(f"{key}={value}\n")
            found = True
            continue
    out.append(line)
if not found:
    out.append(f"{key}={value}\n")
tmp = path + ".tmp"
with open(tmp, "w", encoding="utf-8", newline="\n") as handle:
    handle.writelines(out)
os.chmod(tmp, 0o600)
os.replace(tmp, path)
PY
}

NEW_ENV=0
if [[ ! -f "$ENV_FILE" ]]; then
  NEW_ENV=1
  install -m 0600 "$EXAMPLE_ENV" "$ENV_FILE"
  log "Created $ENV_FILE from the example"
else
  log "Using existing $ENV_FILE"
fi

DOMAIN="${TOI_DOMAIN:-$(env_get TOI_DOMAIN)}"
if [[ -z "$DOMAIN" || "$DOMAIN" == *"example"* || "$DOMAIN" == "toi-pilot.duckdns.org" && "$NEW_ENV" == "1" ]]; then
  if [[ -t 0 ]]; then
    read -rp "DuckDNS hostname (e.g. toi-pilot.duckdns.org): " DOMAIN
  fi
fi
[[ -n "$DOMAIN" && "$DOMAIN" == *.* ]] || die "set TOI_DOMAIN=<name>.duckdns.org"
[[ "$DOMAIN" =~ ^[A-Za-z0-9.-]+$ ]] || die "TOI_DOMAIN must be a bare hostname (no scheme, path or port)"
if [[ "$NEW_ENV" == "1" && -z "${TOI_DOMAIN:-}" && ! -t 0 ]]; then
  die "first install needs TOI_DOMAIN=... (non-interactive shell)"
fi
set_env TOI_DOMAIN "$DOMAIN"

EMAIL="${ACME_EMAIL:-$(env_get ACME_EMAIL)}"
if [[ -z "$EMAIL" || "$EMAIL" == *"example.com"* ]]; then
  if [[ -t 0 ]]; then
    read -rp "Let's Encrypt contact email: " EMAIL
  fi
fi
[[ -n "$EMAIL" && "$EMAIL" == *"@"* ]] || die "set ACME_EMAIL=you@example.com"
if [[ "$NEW_ENV" == "1" && -z "${ACME_EMAIL:-}" && ! -t 0 ]]; then
  die "first install needs ACME_EMAIL=... (non-interactive shell)"
fi
set_env ACME_EMAIL "$EMAIL"

set_env IDENTITY_AUTH_ISSUER "https://$DOMAIN"
set_env TOI_TLS_DIR "$TOI_ROOT/certs"
set_env VALHALLA_DATA_DIR "$TOI_ROOT/valhalla/data"
set_env FCM_SECRET_DIRECTORY "$TOI_ROOT/secrets/fcm"
set_env BACKUP_DIR "$TOI_ROOT/backups"
[[ "$(env_get TOI_IMAGE_TAG)" == CHANGE_ME* || -z "$(env_get TOI_IMAGE_TAG)" ]] && \
  set_env TOI_IMAGE_TAG "pilot-$(date -u +%Y%m%d-%H%M%S)"

ensure_secret() {
  local key="$1" generator="$2" current
  current="$(env_get "$key")"
  if [[ -z "$current" || "$current" == CHANGE_ME* || "$current" == __CHANGE_ME__* ]]; then
    set_env "$key" "$($generator)"
    log "Generated $key"
  fi
}

log "Ensuring secrets (existing values are kept)"
ensure_secret POSTGRES_SUPERUSER_PASSWORD "openssl rand -hex 32"
ensure_secret IDENTITY_DB_PASSWORD "openssl rand -hex 32"
ensure_secret DRIVER_DB_PASSWORD "openssl rand -hex 32"
ensure_secret TRIP_DB_PASSWORD "openssl rand -hex 32"
ensure_secret MATCHING_DB_PASSWORD "openssl rand -hex 32"
ensure_secret PAYMENT_DB_PASSWORD "openssl rand -hex 32"
ensure_secret NOTIFICATION_DB_PASSWORD "openssl rand -hex 32"
ensure_secret RABBITMQ_PASSWORD "openssl rand -hex 32"
ensure_secret IDENTITY_AUTH_SIGNING_KEY "openssl rand -hex 48"
ensure_secret IDENTITY_ADMIN_KEY "openssl rand -hex 24"
ensure_secret IDENTITY_MFA_ENCRYPTION_KEY "openssl rand -base64 32"
chmod 600 "$ENV_FILE"

# FCM is optional. Without a service-account or access-token file the worker
# would fail at startup, so boot with push disabled instead of crash-looping.
FCM_DIR="$(env_get FCM_SECRET_DIRECTORY)"
if [[ -f "$FCM_DIR/service-account.json" || -f "$FCM_DIR/access-token" ]]; then
  log "FCM credential found; push delivery stays enabled"
  set_env NOTIFICATION_MESSAGING_ENABLED "true"
else
  warn "no FCM credential in $FCM_DIR; setting NOTIFICATION_MESSAGING_ENABLED=false"
  warn "add service-account.json (chmod 600) and set the flag true later to enable push"
  set_env NOTIFICATION_MESSAGING_ENABLED "false"
fi
if [[ "$(env_get FCM_PROJECT_ID)" == CHANGE_ME* || -z "$(env_get FCM_PROJECT_ID)" ]]; then
  set_env FCM_PROJECT_ID "toi-pilot"
fi

log "Minting internal service tokens"
bash "$SCRIPT_DIR/mint-service-tokens.sh" --env-file "$ENV_FILE" --write
chmod 600 "$ENV_FILE"

# ---------------------------------------------------------------------------
# 3. Pilot CA + internal TLS certificate
# ---------------------------------------------------------------------------
CERT_DIR="$TOI_ROOT/certs/caddy"
TRUST_DIR="$TOI_ROOT/certs/trust"
PKI_DIR="$TOI_ROOT/pki"

if [[ ! -f "$CERT_DIR/server-chain.crt" || ! -f "$CERT_DIR/server.key" || ! -f "$TRUST_DIR/ca-bundle.crt" ]]; then
  log "Generating pilot CA and internal TLS certificate (SAN DNS:tls)"
  umask 077
  if [[ ! -f "$PKI_DIR/ca.key" || ! -f "$PKI_DIR/ca.crt" ]]; then
    openssl req -x509 -newkey rsa:4096 -sha256 -days 3650 -nodes \
      -keyout "$PKI_DIR/ca.key" -out "$PKI_DIR/ca.crt" \
      -subj "/CN=TOI Pilot Internal CA" \
      -addext "basicConstraints=critical,CA:TRUE" \
      -addext "keyUsage=critical,keyCertSign,cRLSign" >/dev/null 2>&1
  fi
  openssl req -newkey rsa:2048 -nodes \
    -keyout "$CERT_DIR/server.key" -out "$PKI_DIR/server.csr" \
    -subj "/CN=tls" >/dev/null 2>&1
  cat > "$PKI_DIR/server.ext" <<'EOF'
basicConstraints=CA:FALSE
keyUsage=digitalSignature,keyEncipherment
extendedKeyUsage=serverAuth
subjectAltName=DNS:tls,DNS:localhost,IP:127.0.0.1
EOF
  openssl x509 -req -in "$PKI_DIR/server.csr" -CA "$PKI_DIR/ca.crt" \
    -CAkey "$PKI_DIR/ca.key" -CAcreateserial -out "$PKI_DIR/server.crt" \
    -days 825 -sha256 -extfile "$PKI_DIR/server.ext" >/dev/null 2>&1
  cat "$PKI_DIR/server.crt" "$PKI_DIR/ca.crt" > "$CERT_DIR/server-chain.crt"
  umask 022
  chmod 600 "$PKI_DIR/ca.key" "$CERT_DIR/server.key"
  chmod 644 "$PKI_DIR/ca.crt" "$CERT_DIR/server-chain.crt"
  # .NET replaces its trust store with SSL_CERT_FILE, so include the public
  # roots as well. Notification still needs to reach Google FCM over HTTPS.
  if [[ -f /etc/ssl/certs/ca-certificates.crt ]]; then
    cat /etc/ssl/certs/ca-certificates.crt "$PKI_DIR/ca.crt" > "$TRUST_DIR/ca-bundle.crt"
  else
    cp "$PKI_DIR/ca.crt" "$TRUST_DIR/ca-bundle.crt"
  fi
  chmod 644 "$TRUST_DIR/ca-bundle.crt"
else
  log "Internal TLS material already present"
fi

# ---------------------------------------------------------------------------
# 4. Valhalla tiles
# ---------------------------------------------------------------------------
VALHALLA_DIR="$(env_get VALHALLA_DATA_DIR)"
VALHALLA_DIR="${VALHALLA_DIR:-$TOI_ROOT/valhalla/data}"
VALHALLA_IMAGE="$(env_get VALHALLA_IMAGE)"
VALHALLA_IMAGE="${VALHALLA_IMAGE:-ghcr.io/valhalla/valhalla-scripted:latest}"
install -d -m 0755 "$VALHALLA_DIR" "$VALHALLA_DIR/tiles" "$VALHALLA_DIR/config"

if [[ "$SKIP_VALHALLA" == "1" ]]; then
  [[ -f "$VALHALLA_DIR/config/valhalla.json" ]] || die "SKIP_VALHALLA=1 but $VALHALLA_DIR/config/valhalla.json is missing"
  [[ -f "$VALHALLA_DIR/.tiles-complete" ]] || warn "SKIP_VALHALLA=1 but .tiles-complete is missing; assuming tiles are usable"
else
  if [[ ! -f "$VALHALLA_DIR/config/valhalla.json" ]]; then
    log "Writing Valhalla config"
    docker run --rm -v "$VALHALLA_DIR:/data" --entrypoint sh "$VALHALLA_IMAGE" -lc \
      "valhalla_build_config \
         --mjolnir-tile-dir /data/tiles \
         --mjolnir-concurrency 2 \
         --mjolnir-admin /data/admin.sqlite \
         -o /data/config/valhalla.json"
  fi
  if [[ ! -f "$VALHALLA_DIR/.tiles-complete" ]]; then
    if [[ ! -f "$VALHALLA_DIR/vietnam-latest.osm.pbf" ]]; then
      log "Downloading Vietnam OSM extract (~319 MB)"
      curl -fL --retry 3 --retry-delay 5 \
        -o "$VALHALLA_DIR/vietnam-latest.osm.pbf" \
        https://download.geofabrik.de/asia/vietnam/vietnam-latest.osm.pbf
    fi
    log "Building Valhalla tiles (expect 10-30 minutes on 2 OCPU; ~1.1 GB output)"
    docker run --rm -v "$VALHALLA_DIR:/data" --entrypoint valhalla_build_tiles \
      "$VALHALLA_IMAGE" -c /data/config/valhalla.json /data/vietnam-latest.osm.pbf
    touch "$VALHALLA_DIR/.tiles-complete"
  else
    log "Valhalla tiles already present"
  fi
fi

# ---------------------------------------------------------------------------
# 5. Firewall (host) and DuckDNS
# ---------------------------------------------------------------------------
add_iptables_accept() {
  local port="$1"
  if ! iptables -C INPUT -p tcp --dport "$port" -j ACCEPT 2>/dev/null; then
    iptables -I INPUT 1 -p tcp --dport "$port" -j ACCEPT
  fi
}
add_iptables_accept 80
add_iptables_accept 443
if command -v netfilter-persistent >/dev/null 2>&1; then
  netfilter-persistent save >/dev/null 2>&1 || true
fi
if command -v ufw >/dev/null 2>&1 && ufw status 2>/dev/null | grep -q "Status: active"; then
  ufw allow 80/tcp >/dev/null
  ufw allow 443/tcp >/dev/null
fi

DUCK_TOKEN="${DUCKDNS_TOKEN:-}"
if [[ -z "$DUCK_TOKEN" && -f "$TOI_ROOT/duckdns.token" ]]; then
  DUCK_TOKEN="$(cat "$TOI_ROOT/duckdns.token")"
fi
if [[ -n "$DUCK_TOKEN" ]]; then
  printf '%s' "$DUCK_TOKEN" > "$TOI_ROOT/duckdns.token"
  chmod 600 "$TOI_ROOT/duckdns.token"
  DUCK_NAME="${DOMAIN%%.duckdns.org}"
  log "Updating DuckDNS: $DOMAIN"
  curl -fsS "https://www.duckdns.org/update?domains=${DUCK_NAME}&token=${DUCK_TOKEN}&ip=" >/dev/null || \
    warn "DuckDNS update failed; check the token and hostname"
  cat > /etc/cron.d/toi-duckdns <<EOF
# TỚI DuckDNS keepalive. Token is root-only in $TOI_ROOT/duckdns.token.
*/5 * * * * root /usr/bin/curl -fsS "https://www.duckdns.org/update?domains=${DUCK_NAME}&token=${DUCK_TOKEN}&ip=" >/dev/null 2>&1
EOF
  chmod 600 /etc/cron.d/toi-duckdns
else
  warn "DUCKDNS_TOKEN not set; point $DOMAIN at the VM public IPv4 manually"
  warn "  https://www.duckdns.org/update?domains=${DOMAIN%%.duckdns.org}&token=<token>&ip=<public-ip>"
fi

# ---------------------------------------------------------------------------
# 6. systemd unit
# ---------------------------------------------------------------------------
log "Writing /etc/systemd/system/${SERVICE_NAME}.service"
cat > "/etc/systemd/system/${SERVICE_NAME}.service" <<EOF
[Unit]
Description=TỚI zero-cost pilot (Compose project ${SERVICE_NAME})
Requires=docker.service
After=docker.service network-online.target
Wants=network-online.target
StartLimitBurst=3
StartLimitIntervalSec=600

[Service]
Type=oneshot
RemainAfterExit=yes
WorkingDirectory=${REPO_ROOT}
Environment=COMPOSE_PROJECT_NAME=${SERVICE_NAME}
ExecStartPre=/usr/bin/docker compose --env-file ${ENV_FILE} -f ${COMPOSE_FILE} config --quiet
ExecStart=/usr/bin/docker compose --env-file ${ENV_FILE} -f ${COMPOSE_FILE} up -d --wait --no-build
ExecStop=/usr/bin/docker compose --env-file ${ENV_FILE} -f ${COMPOSE_FILE} stop
TimeoutStartSec=900
TimeoutStopSec=120
Restart=on-failure
RestartSec=30

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable --now cron

# ---------------------------------------------------------------------------
# 7. Build images and start
# ---------------------------------------------------------------------------
log "Validating the resolved Compose model"
docker compose --env-file "$ENV_FILE" -f "$COMPOSE_FILE" config --quiet

log "Building backend images (sequential to limit memory on 2 OCPU / 12 GB)"
COMPOSE_PARALLEL_LIMIT=1 docker compose --env-file "$ENV_FILE" -f "$COMPOSE_FILE" build

log "Starting ${SERVICE_NAME} (waits for healthchecks; first Caddy ACME request may take a minute)"
if ! systemctl restart "$SERVICE_NAME"; then
  systemctl status "$SERVICE_NAME" --no-pager || true
  die "stack failed to become healthy; inspect: journalctl -u ${SERVICE_NAME} -n 200"
fi
systemctl enable "$SERVICE_NAME"

# ---------------------------------------------------------------------------
# 8. Cron: backups, healthcheck, log rotation
# ---------------------------------------------------------------------------
cat > /etc/cron.d/toi-backup <<EOF
# TỚI daily PostgreSQL + config backup. See scripts/deploy/backup.sh.
15 3 * * * root /bin/bash ${REPO_ROOT}/scripts/deploy/backup.sh >> ${TOI_ROOT}/logs/backup.log 2>&1
EOF
chmod 600 /etc/cron.d/toi-backup

cat > /etc/cron.d/toi-health <<EOF
# TỚI health probe every 5 minutes. Failures go to syslog.
*/5 * * * * root /bin/bash ${REPO_ROOT}/scripts/deploy/healthcheck.sh --quiet || /usr/bin/logger -t toi-health "pilot healthcheck failed"
EOF
chmod 600 /etc/cron.d/toi-health

cat > /etc/logrotate.d/toi <<EOF
${TOI_ROOT}/logs/*.log {
  daily
  rotate 14
  compress
  missingok
  notifempty
  copytruncate
}
EOF

# ---------------------------------------------------------------------------
# 9. Summary
# ---------------------------------------------------------------------------
PUBLIC_IP="$(curl -fsS --max-time 5 https://api.ipify.org 2>/dev/null || true)"
cat <<EOF

TỚI pilot install complete.

  Public URL : https://${DOMAIN}/
  Public IP  : ${PUBLIC_IP:-unknown}
  Env file   : ${ENV_FILE} (mode 600; never commit)
  Compose    : ${COMPOSE_FILE}
  Project    : ${SERVICE_NAME}
  Tiles      : ${VALHALLA_DIR}
  Backups    : $(env_get BACKUP_DIR)

Required OCI console steps if not done yet:
  1. VCN -> Security Lists -> Default Security List -> Add Ingress Rules:
     source 0.0.0.0/0, TCP, destination ports 80 and 443.
     Keep SSH 22 restricted to your own IP.
  2. Confirm the VM has a public IPv4 and ${DOMAIN} resolves to it.

Next:
  - Put the FCM service-account JSON in $(env_get FCM_SECRET_DIRECTORY)/service-account.json,
    chmod 600, then set NOTIFICATION_MESSAGING_ENABLED=true in the env file and run:
      sudo systemctl restart ${SERVICE_NAME}
  - Run a restore drill after the first backup:
      sudo bash scripts/deploy/restore.sh --backup /opt/toi/backups/daily/<file>.tar.gz
  - Read docs/DEPLOY-ZERO-COST.md for security caveats, updates and rollback.

Never publish PostgreSQL 5432, Redis 6379, RabbitMQ 5672/15672 or Valhalla 8002.
EOF
