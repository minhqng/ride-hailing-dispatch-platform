# TỚI zero-cost pilot bundle

This directory is the **only** production/pilot deployment surface. It does not
merge with `compose.yaml` or `compose.integration.yaml`, and its Compose project
is always `toi-prod`.

| File | Purpose |
| --- | --- |
| `compose.yaml` | 12 services: PostgreSQL, Redis, RabbitMQ, Gateway, Trip, Driver, Matching, Payment, Identity, Notification, Valhalla, Caddy. Only Caddy publishes 80/443. |
| `Caddyfile` | Public HTTPS + Let's Encrypt, `/auth/*` and `/notifications/*` routing, SSE-safe proxying, internal TLS on 8443-8450. |
| `.env.prod.example` | Every required secret/path with placeholders. Copy to `.env.prod`; never commit. |
| `../../scripts/deploy/install-oracle-free.sh` | Ubuntu VM bootstrap: Docker, swap, secrets, CA, Valhalla tiles, systemd, cron. |
| `../../scripts/deploy/backup.sh` | All PostgreSQL DBs, roles, Caddy state, Rabbit definitions, config; retention. |
| `../../scripts/deploy/restore.sh` | Disposable restore drill by default; guarded in-place restore. |
| `../../scripts/deploy/healthcheck.sh` | Containers, internal services, public HTTPS, certificate, disk, backup age. |
| `../../scripts/deploy/mint-service-tokens.sh` | Rotates the Trip/Driver/Matching HS256 service tokens. |

Full runbook and cost/risk notes: [`docs/08 — Operations`](../../docs/08-operations-testing-and-release.md).

## Quick start (Oracle Always Free Ubuntu VM)

```bash
# On the VM, from the repository root
sudo TOI_DOMAIN=toi-pilot.duckdns.org \
     ACME_EMAIL=you@example.com \
     DUCKDNS_TOKEN=<duckdns-token> \
     bash scripts/deploy/install-oracle-free.sh
```

Run later Compose commands as root or a user in the `docker` group.

The installer:

1. installs Docker Engine + Compose, 4 GB swap, `iptables-persistent`, cron;
2. creates `/opt/toi/{certs,pki,valhalla,backups,secrets}` outside the repo;
3. generates `deploy/prod/.env.prod` (mode 0600) with fresh DB/broker/Identity
   secrets and 90-day service tokens;
4. creates a pilot CA and an internal TLS certificate with `SAN DNS:tls`;
5. downloads the Vietnam OSM extract and builds Valhalla tiles (~1.1 GB);
6. builds the seven .NET images sequentially, starts the `toi-prod` systemd
   unit with `docker compose up -d --wait`, and installs backup/health cron.

It is idempotent. Existing secrets, certificates and tiles are kept.

## Manual first boot (if you do not use the installer)

```bash
cp deploy/prod/.env.prod.example deploy/prod/.env.prod
chmod 600 deploy/prod/.env.prod
# Fill every CHANGE_ME / __CHANGE_ME__ value. Generate:
#   openssl rand -hex 32        (DB/broker passwords)
#   openssl rand -hex 48        (Identity signing key)
#   openssl rand -hex 24        (Identity admin key)
#   openssl rand -base64 32     (Identity MFA key)
bash scripts/deploy/mint-service-tokens.sh --write

# Create ${TOI_TLS_DIR}/caddy/server-chain.crt + server.key and
# ${TOI_TLS_DIR}/trust/ca-bundle.crt (the installer does this).

docker compose --env-file deploy/prod/.env.prod \
  -f deploy/prod/compose.yaml config --quiet
docker compose --env-file deploy/prod/.env.prod \
  -f deploy/prod/compose.yaml build
docker compose --env-file deploy/prod/.env.prod \
  -f deploy/prod/compose.yaml up -d --wait
```

The stack refuses to start without the CA files. That is intentional: the
services run with `ASPNETCORE_ENVIRONMENT=Production`, and the product code
rejects plain-HTTP authority URLs outside Development.

## Firebase Cloud Messaging

Put the Google service-account JSON at
`/opt/toi/secrets/fcm/service-account.json`, `chmod 600`, then set:

```dotenv
FCM_PROJECT_ID=<real-project-id>
FCM_SECRET_DIRECTORY=/opt/toi/secrets/fcm
FCM_SERVICE_ACCOUNT_FILE=/run/secrets/fcm/service-account.json
NOTIFICATION_MESSAGING_ENABLED=true
```

The directory is bind-mounted read-only at `/run/secrets/fcm`. It must stay
outside the repository. Without credentials, the installer disables push
(`NOTIFICATION_MESSAGING_ENABLED=false`) so Notification still boots.

## Validation (no containers started)

```bash
docker compose --env-file deploy/prod/.env.prod \
  -f deploy/prod/compose.yaml config --quiet

# If Caddy is installed:
caddy validate --config deploy/prod/Caddyfile --adapter caddyfile
```

`docker compose config` is the authoritative check for interpolation, networks,
healthchecks and published ports. It does not contact the Docker daemon.

## Public surface

| Port | Service | Exposure |
| --- | --- | --- |
| 80 | Caddy | Public, HTTP->HTTPS redirect only |
| 443 | Caddy | Public HTTPS (Let's Encrypt) |
| 5432 | PostgreSQL | Private `data` network only |
| 6379 | Redis | Private `data` network only; no AUTH support in app |
| 5672/15672 | RabbitMQ | Private `data` network only |
| 8002 | Valhalla | Private `app` network only |
| 8080 (container) | Backends | Private `app` network only; no host port |
| 8443-8450 | Caddy internal TLS | Private `app` network only |

Do not add `ports:` to any service except Caddy. Do not publish Valhalla
directly; the Gateway owns auth, caching and rate limiting.

## Update / rollback

```bash
# Build a new tag (change TOI_IMAGE_TAG in .env.prod first)
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml build
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml up -d --no-build

# Rollback to the previous tag
TOI_IMAGE_TAG=pilot-<previous> docker compose --env-file deploy/prod/.env.prod \
  -f deploy/prod/compose.yaml up -d --no-build
```

Database migrations run on startup (`DatabaseMigrate__OnStartup=true`). A
rollback to an older binary after a forward migration is not guaranteed. Back
up first and read `docs/08-operations-testing-and-release.md` before updating.

## Safety

- Never commit `deploy/prod/.env.prod`, certificates, dumps or FCM JSON.
- Never run the installer on the development Windows/WSL host.
- Never use `docker compose down -v` on `toi-prod` without a verified backup.
- The integration project is `ride-hailing-mobile-integration`; this bundle is
  `toi-prod`. They do not share containers or volumes.
