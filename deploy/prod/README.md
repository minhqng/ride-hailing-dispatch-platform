# Production bundle (single host)

Self-contained Compose bundle for running TỚI on one host. It does not merge
with `compose.yaml` or `compose.integration.yaml`; its project name is always
`toi-prod`. Step-by-step instructions, backup/restore and troubleshooting are in
[docs/operations.md](../../docs/operations.md#6-single-host-production).

| File | Purpose |
| --- | --- |
| `compose.yaml` | 12 services: PostgreSQL, Redis, RabbitMQ, Gateway, Trip, Driver, Matching, Payment, Identity, Notification, Valhalla, Caddy |
| `Caddyfile` | Public HTTPS with Let's Encrypt, SSE-safe proxying, internal TLS on 8443–8450 |
| `.env.prod.example` | Every required secret and path as a placeholder; copy to `.env.prod` (never commit) |
| `../../scripts/deploy/install-oracle-free.sh` | Ubuntu host bootstrap: Docker, swap, secrets, internal CA, Valhalla tiles, systemd unit, cron |
| `../../scripts/deploy/backup.sh`, `restore.sh` | Backups with retention; restore drill by default, guarded in-place restore |
| `../../scripts/deploy/healthcheck.sh` | Containers, internal services, public HTTPS, certificate, disk, backup age |
| `../../scripts/deploy/mint-service-tokens.sh` | Mint or rotate the Trip/Driver/Matching service tokens |

## Quick start

```bash
# On the host, from the repository root
sudo TOI_DOMAIN=<domain> ACME_EMAIL=<email> DUCKDNS_TOKEN=<duckdns-token> \
  bash scripts/deploy/install-oracle-free.sh
```

The installer is idempotent and keeps existing secrets, certificates and
tiles. Manual alternative:

```bash
cp deploy/prod/.env.prod.example deploy/prod/.env.prod && chmod 600 deploy/prod/.env.prod
# fill every CHANGE_ME value (openssl rand -hex 32 / -hex 48 / -base64 32)
bash scripts/deploy/mint-service-tokens.sh --write
# create ${TOI_TLS_DIR}/caddy/server-chain.crt, server.key and ${TOI_TLS_DIR}/trust/ca-bundle.crt
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml config --quiet
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml build
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml up -d --wait
```

Services run with `ASPNETCORE_ENVIRONMENT=Production` and refuse plain-HTTP
authority URLs, so the stack does not start without the internal CA files.
Trip, Driver, Matching and Identity migrate on startup; Payment and Notification
need their SQL schema applied once (see the operations guide).

Not enabled in this bundle: sandbox online payment, scheduled rides and Ride
Rescue. `DRIVER_OFFER_TTL_SECONDS` defaults to 120 and `MATCHING_RADIUS_METERS`
to 20000.

## Firebase Cloud Messaging

Place the service-account JSON at `/opt/toi/secrets/fcm/service-account.json`
(mode 600) and set `FCM_PROJECT_ID`, `FCM_SECRET_DIRECTORY=/opt/toi/secrets/fcm`,
`FCM_SERVICE_ACCOUNT_FILE=/run/secrets/fcm/service-account.json`,
`NOTIFICATION_MESSAGING_ENABLED=true`. Without credentials keep
`NOTIFICATION_MESSAGING_ENABLED=false` so Notification still starts.

## Exposure

| Port | Service | Exposure |
| --- | --- | --- |
| 80 / 443 | Caddy | Public (HTTP redirects to HTTPS) |
| 5432, 6379, 5672/15672 | PostgreSQL, Redis, RabbitMQ | Internal `data` network only |
| 8002 | Valhalla | Internal `app` network only |
| 8080 (container) | Backends | Internal `app` network only |
| 8443–8450 | Caddy internal TLS | Internal `app` network only |

Only Caddy may have `ports:`. Redis runs without AUTH and must stay internal.
The Gateway does not rate limit; do not expose Valhalla or backends directly.

## Update and rollback

```bash
sudo bash scripts/deploy/backup.sh
# set the new TOI_IMAGE_TAG in .env.prod
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml build
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml up -d --no-build --wait
# rollback
TOI_IMAGE_TAG=<previous-tag> docker compose --env-file deploy/prod/.env.prod \
  -f deploy/prod/compose.yaml up -d --no-build --wait
```

Migrations only move forward; an older binary on a newer schema is not
guaranteed to work, so always back up first.

## Safety

- Never commit `.env.prod`, certificates, dumps or FCM JSON.
- Never run the installer on a development machine.
- Never run `docker compose down -v` on `toi-prod` without a verified backup.
