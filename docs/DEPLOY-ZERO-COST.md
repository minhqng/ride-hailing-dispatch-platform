# TỚI zero-cost pilot deployment

Status: deployment bundle prepared. Configuration was validated with
`docker compose config` and `caddy validate`; no containers were started and the
running development/integration stack was not touched.

This is a **pilot**, not a carrier-grade production platform. It is designed to
run on free tiers with no fixed monthly cost, with explicit single-host and
no-SLA risks documented below.

---

## 1. What is included

| Piece | Choice |
| --- | --- |
| Compute | Oracle Cloud Always Free Ampere A1, 2 OCPU / 12 GB (or a home PC with Cloudflare Tunnel) |
| OS | Ubuntu 24.04 LTS (ARM or x86) |
| Runtime | Docker Engine + Compose plugin, systemd unit `toi-prod` |
| Edge | Caddy 2.10.2, public 80/443, Let's Encrypt |
| DNS | Free DuckDNS subdomain (`*.duckdns.org`) |
| Database | PostgreSQL 18.6, one database/role per service |
| Cache/projection | Redis 8.10.2 (private, no AUTH support in app) |
| Broker | RabbitMQ 4.3.6 with management plugin (private) |
| Services | Gateway, Trip, Driver, Matching, Payment, Identity, Notification |
| Routing | Valhalla with Vietnam OSM tiles (self-hosted) |
| Push | Firebase Cloud Messaging (free) |
| Monitoring | Uptime Kuma and/or Grafana OSS + Prometheus (optional, self-hosted) |

Files:

- `deploy/prod/compose.yaml` — the 12-service pilot stack.
- `deploy/prod/Caddyfile` — public HTTPS, routing, SSE, internal TLS.
- `deploy/prod/.env.prod.example` — every required value with placeholders.
- `deploy/prod/README.md` — quick start.
- `scripts/deploy/install-oracle-free.sh` — VM bootstrap.
- `scripts/deploy/backup.sh`, `restore.sh`, `healthcheck.sh`.
- `scripts/deploy/mint-service-tokens.sh` — service-token rotation.

---

## 2. Architecture

```text
Android / iOS
      |
      |  HTTPS 443 (Let's Encrypt)
      v
+----------------------------- Caddy (toi-prod) -----------------------------+
|  /auth/*            -> identity:8080                                       |
|  /notifications/*   -> notification:8080                                   |
|  /rides/*/events    -> gateway:8080 (SSE, flush_interval -1)               |
|  everything else    -> gateway:8080                                        |
|                                                                            |
|  internal TLS :8443 trip      :8444 driver     :8445 matching              |
|               :8446 identity  :8447 payment    :8448 gateway               |
|               :8449 notification             :8450 valhalla                |
+----------------------------------------------------------------------------+
      | app network (internal)                       | data network (internal)
      v                                              v
 Gateway -> trip/driver/matching                 PostgreSQL
 Trip/Driver/Matching -> RabbitMQ  <-------------- RabbitMQ
 Trip/Driver/Matching -> Redis (projection) <----- Redis
 Gateway -> Valhalla (through Caddy :8450)
 Trip pricing -> Valhalla:8002 (internal app network, no public port)
 Notification -> FCM (egress only; no published port)
```

Key properties:

- Only Caddy publishes host ports `80` and `443`. PostgreSQL, Redis, RabbitMQ,
  Valhalla and all backends have no host ports.
- `app` and `data` Docker networks are `internal: true`. `edge` exists only for
  Caddy ACME egress and Notification FCM egress.
- Caddy terminates internal TLS because the product code rejects plain-HTTP
  authority URLs when `ASPNETCORE_ENVIRONMENT=Production`. The internal
  certificate has `SAN DNS:tls`; services trust it via
  `SSL_CERT_FILE=/run/toi/trust/ca-bundle.crt`.
- Compose project name is fixed to `toi-prod`, so it cannot stop or recreate
  `ride-hailing-mobile` or `ride-hailing-mobile-integration`.

---

## 3. Cost: what is actually 0đ

Oracle's Always Free page (retrieved 2026-11-27) lists the Ampere A1 allowance
as **1,500 OCPU-hours and 9,000 GB-hours per month**, which is equivalent to
**2 OCPU + 12 GB RAM running continuously**. Older guides that promise
4 OCPU / 24 GB are out of date; verify the console at signup.

| Resource | 0đ limit | Used here |
| --- | --- | --- |
| Ampere A1 compute | 1,500 OCPU-h + 9,000 GB-h/month (2 OCPU/12 GB continuous) | 1 VM, 2 OCPU/12 GB |
| AMD micro compute | Up to 2 × `VM.Standard.E2.1.Micro` (1/8 OCPU, 1 GB each) | Not used (too small) |
| Block volume | 200 GB total, boot + block combined; 5 volume backups | 100 GB boot + optional 100 GB data |
| Object Storage | 20 GB combined Standard/Infrequent/Archive; 50k requests/month | Optional offsite backups |
| Outbound transfer | 10 TB/month | API + tiles + backups |
| VCN | 2 VCNs for Always Free tenancies | 1 |
| Load balancer | 1 flexible, 10 Mbps | Not used (Caddy on the VM) |
| Monitoring | 500M ingestion + 1B retrieval data points/month | Optional |
| Notifications | 1M HTTPS + 1,000 email/month | Optional |
| DuckDNS | Free subdomain (one is enough) | 1 |
| Let's Encrypt | Free 90-day certificates | 1 hostname |
| Cloudflare Tunnel | Free; named tunnels need a domain on Cloudflare's free plan | PC fallback |
| Firebase Cloud Messaging | Free | Push |
| Docker, PostgreSQL, Redis, RabbitMQ, Caddy, Valhalla, Uptime Kuma, Grafana OSS | Free/open source | Yes |

### Unavoidable or potentially billable

| Item | Reality |
| --- | --- |
| Oracle card verification | A valid card is required to create the account. Oracle may place a temporary authorization hold; it is not a subscription charge. |
| Always Free overages | If you exceed 2 OCPU/12 GB, 200 GB, 10 TB egress, etc., the account can be charged. Use compartment quotas and budget alerts. |
| Reserved/extra public IPv4 | One ephemeral public IPv4 on the instance VNIC is normally included; extra or reserved addresses can be billable. Use one and verify the console price for your tenancy. |
| Idle reclamation | Oracle may reclaim idle Always Free instances (see §10). This is a availability risk, not a cash cost. |
| Optional domain | 0đ with DuckDNS; a custom `.com`/`.vn` domain costs roughly 200k–400k VND/year. |
| Home PC fallback | Electricity and Internet; hardware you already own. |
| iOS App Store | Apple Developer Program is 99 USD/year if you ship iOS. Android builds are free. |
| SMS/email OTP | Not included; Identity uses passwords + TOTP. SMS providers charge. |
| Payment provider | Not included; the pilot Payment service does not move real money. |
| Paid support/SLA | None. Free tiers are best-effort. |

**Bottom line:** 0đ/month is achievable with Oracle Always Free + DuckDNS +
Let's Encrypt + FCM, staying within the limits above. There is no fixed fee,
but there is no SLA and no support contract.

---

## 4. Oracle Cloud Always Free: exact console steps

1. Create an Oracle Cloud account at <https://www.oracle.com/cloud/free/>.
   - Use a real card for identity verification. A temporary hold may appear;
     it is refunded. Do not upgrade to Pay As You Go unless you accept overage
     billing.
   - Choose a **home region** close to Vietnam (Singapore or Japan are common).
     The home region cannot be changed later, and Always Free resources must be
     created there.
2. Create a VCN (or accept the wizard default). Keep one public subnet.
3. Create a compute instance:
   - Shape: **VM.Standard.A1.Flex**, **2 OCPUs**, **12 GB memory**.
   - Image: **Ubuntu 24.04** (aarch64).
   - Boot volume: **100 GB** (counts against the 200 GB Always Free block
     allowance). Optionally attach another 100 GB block volume for backups.
   - Assign a public IPv4 address. Do not reserve extra public IPs.
   - Add your SSH public key.
   - If you see **"Out of host capacity"**, retry another availability domain or
     wait; A1 capacity is not guaranteed.
4. OCI Networking → VCN → Security Lists → Default Security List → Add ingress:
   - Source `0.0.0.0/0`, IP protocol TCP, destination ports `80` and `443`.
   - Keep SSH `22` restricted to your own IP. Do not open 5432/6379/5672/15672/
     8002/8080-8089.
5. SSH in and install the bundle:

```bash
sudo apt-get update && sudo apt-get install -y git
sudo git clone <your-repo-url> /opt/toi/app
cd /opt/toi/app

sudo TOI_DOMAIN=toi-pilot.duckdns.org \
     ACME_EMAIL=you@example.com \
     DUCKDNS_TOKEN=<duckdns-token> \
     bash scripts/deploy/install-oracle-free.sh
```

The installer also applies host `iptables` ACCEPT rules for 80/443 and persists
them. On Oracle Ubuntu images this is required in addition to the Security List,
because the base image ends its INPUT chain with a REJECT rule.

> The script assumes a fresh Ubuntu VM. It installs Docker, creates 4 GB swap,
> writes `/opt/toi`, generates secrets and certificates, builds Valhalla tiles,
> builds the .NET images, and enables `toi-prod.service`. It is idempotent.

### If you prefer manual setup

```bash
# Docker (official apt repo)
sudo install -m 0755 -d /etc/apt/keyrings
curl -fsSL https://download.docker.com/linux/ubuntu/gpg | sudo tee /etc/apt/keyrings/docker.asc >/dev/null
sudo chmod a+r /etc/apt/keyrings/docker.asc
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] \
https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo $VERSION_CODENAME) stable" \
  | sudo tee /etc/apt/sources.list.d/docker.list >/dev/null
sudo apt-get update
sudo apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
sudo systemctl enable --now docker
```

Then follow `deploy/prod/README.md`. Do not start the stack until the env file,
TLS files and Valhalla tiles exist.

---

## 5. DNS and TLS

1. Create a free DuckDNS subdomain, e.g. `toi-pilot.duckdns.org`, pointing at
   the VM public IPv4. The installer can keep it updated:

```bash
curl "https://www.duckdns.org/update?domains=toi-pilot&token=<token>&ip="
```

2. Caddy obtains a Let's Encrypt certificate automatically. Keep inbound 80 and
   443 open:
   - 80 serves the explicit HTTP→HTTPS redirect (and can serve HTTP-01).
   - 443 is used for TLS-ALPN-01 and all API traffic.
3. Certificate state lives in the `toi-prod_caddydata` Docker volume. Back it up
   (`backup.sh` does) or let Caddy re-issue after a rebuild. Re-issuing too often
   can hit Let's Encrypt limits: **50 certificates per registered domain per 7
   days**, **5 certificates per exact identifier set per 7 days**, and **5
   authorization failures per identifier per hour**. Use the staging CA while
   debugging.

Caddyfile facts:

- HSTS, `X-Content-Type-Options`, `X-Frame-Options`, `Referrer-Policy`,
  `Permissions-Policy`, deny-by-default CSP, `-Server`.
- `request_body max_size 2MB`; header cap 16 KB.
- `read_header 10s`, `read_body 30s`, `idle 5m`, response `write 0` for SSE.
- SSE routes use `flush_interval -1` and zero proxy read/write timeouts.
- `/auth/*` goes to Identity; `/notifications/*` to Notification; everything
  else to Gateway.

### Cloudflare Tunnel alternative (home PC / CGNAT)

Use this when you cannot open 80/443 or do not want a public IP:

1. In `.env.prod` set `TOI_HTTP_BIND=127.0.0.1`, keep `TOI_HTTP_PORT=80`, and do
   not publish 443.
2. Use the HTTP-only Caddy site shown in the commented block at the bottom of
   `deploy/prod/Caddyfile` (Cloudflare terminates public TLS).
3. Run `cloudflared`:

```bash
cloudflared tunnel login
cloudflared tunnel create toi-pilot
cloudflared tunnel route dns toi-pilot toi.example.com
cloudflared tunnel run --url http://localhost:80 toi-pilot
```

A named tunnel needs a domain managed by Cloudflare (free plan is enough). A
Quick Tunnel (`cloudflared tunnel --url http://localhost:80`) is free but
ephemeral and unsuitable for a stable mobile build. With a tunnel, do **not**
open 80/443 in OCI or the host firewall; the connection is outbound-only.

---

## 6. First boot and smoke test

After the installer reports success:

```bash
# Public edge
curl -fsS https://toi-pilot.duckdns.org/health/ready
# -> {"status":"ready","service":"gateway"}

# Internal health (no host ports)
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml ps
sudo bash scripts/deploy/healthcheck.sh
```

Create the first Rider (public registration; Riders are approved immediately):

```bash
curl -fsS -X POST https://toi-pilot.duckdns.org/auth/register \
  -H 'Content-Type: application/json' \
  -d '{"accountIdentifier":"rider@example.com","password":"<12+ chars>","role":"Rider","displayName":"Pilot Rider"}'
```

Create an approved Driver with the admin key (drivers created through public
registration stay pending until approved):

```bash
curl -fsS -X POST https://toi-pilot.duckdns.org/auth/accounts \
  -H "X-Identity-Admin-Key: $(grep '^IDENTITY_ADMIN_KEY=' deploy/prod/.env.prod | cut -d= -f2-)" \
  -H 'Content-Type: application/json' \
  -d '{"accountIdentifier":"driver@example.com","password":"<12+ chars>","role":"Driver","displayName":"Pilot Driver"}'
```

Or approve a self-registered driver:

```bash
curl -fsS -X POST https://toi-pilot.duckdns.org/auth/accounts/driver%40example.com/approve \
  -H "X-Identity-Admin-Key: <key>"
```

Login:

```bash
curl -fsS -X POST https://toi-pilot.duckdns.org/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"accountIdentifier":"rider@example.com","password":"<password>"}'
```

A successful login returns an access token (15 minutes) and refresh token
(30 days). Never paste tokens into tickets, logs or screenshots.

> The Android client must be built with the public base URLs, for example
> `-PgatewayBaseUrl=https://toi-pilot.duckdns.org/` and
> `-PidentityBaseUrl=https://toi-pilot.duckdns.org/`. The app's demo Intent
> token injection is a debug/demo path, not a production login flow.

---

## 7. Operations

Run Compose/scripts as root (or a user in the `docker` group). The installer's
systemd unit runs as root because Docker socket access is root-equivalent.

### Backups

`scripts/deploy/backup.sh` (installed daily at 03:15 by the installer) writes
`/opt/toi/backups/daily/toi-<UTC>.tar.gz` containing:

- `pg_dump -Fc` for `identity_db`, `driver_db`, `trip_db`, `matching_db`,
  `payment_db`, `notification_db`;
- `pg_dumpall --globals-only` (roles/grants);
- Caddy data volume (certificates/state);
- RabbitMQ definitions;
- `compose.yaml`, `Caddyfile`, `.env.prod` (contains secrets), Postgres init
  script, `docker compose ps`, versions;
- SHA256 manifest.

Retention defaults: 14 daily files, 8 weekly files (Sunday copies). Configure
with `BACKUP_RETENTION_DAYS` and `BACKUP_WEEKLY_KEEP`. The archive is mode 0600
and contains PII and secrets. For offsite copies:

- Oracle Object Storage: 20 GB Always Free. Use `rclone` with an OCI S3
  credential; set `BACKUP_RCLONE_REMOTE=oci:toi-backups`.
- Or `BACKUP_GPG_RECIPIENT` to encrypt before copying.

Run a **restore drill** after the first backup and monthly thereafter:

```bash
sudo bash scripts/deploy/restore.sh --backup /opt/toi/backups/daily/toi-<stamp>.tar.gz
```

The drill starts a disposable `postgres:18.6`, restores every database, checks
that each has public tables, and removes the container/volume. It does not
touch `toi-prod`.

In-place restore is destructive and requires explicit confirmation:

```bash
sudo bash scripts/deploy/restore.sh \
  --backup /opt/toi/backups/daily/toi-<stamp>.tar.gz \
  --in-place --confirm-production
```

It stops the app services, drops/recreates the six databases, restores them,
and starts services with `up -d --wait`. Take a fresh backup before any in-place
restore. Caddy state is restored only with `--with-caddy`.

### Logs and monitoring

```bash
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml logs -f --tail=200
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml ps
journalctl -u toi-prod -n 200
```

Docker `json-file` logs are capped at 10 MB × 5 per container. The installer
also rotates `/opt/toi/logs/*.log` daily for 14 days.

Optional free monitoring, hosted outside the pilot VM to save RAM:

- **Uptime Kuma** (self-hosted, free): HTTP(s) monitor
  `https://toi-pilot.duckdns.org/health/ready` every 60 s, plus TCP monitors for
  SSH. Run it on a PC:

```bash
docker run -d --name uptime-kuma --restart unless-stopped \
  -p 127.0.0.1:3001:3001 -v uptime-kuma:/app/data louislam/uptime-kuma:1
```

  Create a **Push** monitor and put its URL in `UPTIME_KUMA_PUSH_URL`; the
  cron-installed `healthcheck.sh --quiet` will push up/down.

- **Grafana OSS + Prometheus** (free, self-hosted). The services export
  OpenTelemetry when `OTEL_EXPORTER_OTLP_ENDPOINT` is set; a collector can
  translate OTLP metrics to Prometheus. For a 2 OCPU pilot, prefer Uptime Kuma
  plus the existing `/health/*` endpoints, or use OCI Monitoring's Always Free
  allowance. Do not run a full observability stack on the same 12 GB VM unless
  you have measured the headroom.

Alert on: healthcheck failure, TLS expiry < 14 days, disk > 85%, backup age >
30 h, container restart count, `postgres pg_isready`, RabbitMQ queue depth.

### Updates and rollback

Images are tagged from `TOI_IMAGE_TAG` (for example `pilot-20261127-120000`).

```bash
# 1. Back up and record the current tag.
sudo bash scripts/deploy/backup.sh

# 2. Update code, set a new tag in deploy/prod/.env.prod, build and recreate.
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml build
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml up -d --no-build --wait

# 3. Roll back the binaries if needed.
TOI_IMAGE_TAG=pilot-<previous> \
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml up -d --no-build --wait
```

Database migrations run on startup (`DatabaseMigrate__OnStartup=true` on Trip,
Driver, Matching, Identity). They are forward-only in practice. Rolling an old
binary back onto a newer schema is **not guaranteed**; if a release contains a
destructive migration, restore the pre-update backup instead of rolling back.
Test updates on a staging copy (a second Compose project and volume set) before
touching the pilot.

Caddyfile-only changes:

```bash
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  exec caddy caddy reload --config /etc/caddy/Caddyfile
```

Service-token rotation (90-day default):

```bash
sudo bash scripts/deploy/mint-service-tokens.sh --write
docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml \
  up -d --no-deps --force-recreate trip driver matching
```

Identity signing-key rotation invalidates every access, refresh and service
token. Rotate during a maintenance window, then recreate all services.

---

## 8. Security caveats

This pilot is **not** hardened for hostile, high-value production:

1. **Single host, single point of failure.** One VM runs the edge, databases,
   broker and all services. Disk/VM loss means downtime; restore from backup.
2. **Shared HS256 signing key.** Identity, Gateway, Trip, Driver, Matching and
   Notification all use the same `IDENTITY_AUTH_SIGNING_KEY`. There is no `kid`,
   JWKS or automatic rotation. A key leak lets an attacker mint any Rider,
   Driver or service token. Keep it in `.env.prod` (0600), never in git or logs.
3. **Long-lived service tokens.** Trip/Driver/Matching service JWTs default to
   90 days and are read at startup. Rotate quarterly (or after any suspicion)
   and restart those services. There is no refresh endpoint.
4. **Redis has no authentication.** The application code does not support
   `requirepass`. Redis is isolated on the `internal` data network and has no
   published port. Anyone with root on the host or Docker access can read it.
5. **RabbitMQ AMQP is plaintext inside Docker.** `Messaging__Tls=false`; the
   broker is private and the management UI is not published. Host compromise
   exposes message contents.
6. **Valhalla has no auth/TLS.** It is reachable only through Caddy `:8450` and
   the authenticated Gateway `/routing` routes. Never publish 8002.
7. **Caddy has no WAF or rate-limit plugin.** Gateway/JWT auth is the main gate.
   For public exposure, put Cloudflare's free proxy in front (orange cloud) or
   add rate limiting at the edge; both add another no-SLA dependency.
8. **Internal CA key on disk.** `/opt/toi/pki/ca.key` can mint internal certs.
   It is root-only and not mounted into services. Rotate the CA and server cert
   if the host is compromised.
9. **Backups contain PII and secrets.** Encrypt offsite copies, restrict access,
   and test deletion/retention. Do not put backups in the git working tree.
10. **FCM service account is a secret.** Keep it in
    `/opt/toi/secrets/fcm/service-account.json`, mode 0600, mounted read-only.
    Never commit `google-services.json` or the service-account JSON.
11. **Identity production slice is new.** Use strong passwords, enable TOTP for
    operators, protect `IDENTITY_ADMIN_KEY`, and review `/auth/accounts`
    responses. There is no email verification or password reset in this bundle.
12. **No audit log shipping.** Container logs are local and rotated. If you need
    retention beyond the host, ship them to a free external store and protect
    them as PII.
13. **Docker socket is root-equivalent.** Anyone in the `docker` group can own
    the host. Keep SSH key-only, disable password login, and restrict the OCI
    Security List. Secrets are passed as container environment variables, so
    `docker inspect` (root/docker-group) exposes them; this is a pilot
    convenience, not a hardware-backed secret store.
14. **Android demo tokens.** `scripts/demo/toi-backend-bootstrap.ps1` and the
    `ToiDemoActivity` Intent extras are debug-only. Do not ship a production APK
    that accepts tokens from Intents or uses the loopback gateway URL.

---

## 9. Free-tier and no-SLA risks

- **No SLA, no support.** Oracle Always Free, DuckDNS, Let's Encrypt, Cloudflare
  Tunnel and FCM are best-effort. Outages are possible and you have no contractual
  remedy.
- **Idle reclamation.** Oracle may reclaim an Always Free instance if, over 7
  days, CPU 95th percentile < 20%, network < 20%, and (for A1) memory < 20%.
  A low-traffic pilot can qualify. Keep offsite backups, monitor uptime, and be
  ready to recreate the VM. Running a small monitoring/backup load does not
  guarantee exemption.
- **Capacity shortages.** A1 capacity is not guaranteed; "out of host capacity"
  is common. Retry or use a different availability domain. The AMD micro shape
  (1 GB) cannot run this stack.
- **Free-tier changes.** Providers can change limits, terms or pricing. Review
  the Oracle console and budget alerts monthly. Do not upgrade to Pay As You Go
  without understanding overage charges.
- **Card verification.** Oracle requires a card. A temporary hold may appear;
  it is not a charge. Use a card with a low limit and monitor the account.
- **Home region lock.** Always Free resources must be in the tenancy home
  region. Moving regions means rebuilding.
- **DuckDNS dependency.** If DuckDNS is unavailable or the subdomain lapses,
  HTTPS and mobile base URLs break. Keep the token and renewal/update job
  healthy; a custom domain is a cheap fallback.
- **Let's Encrypt rate limits.** Rebuilding Caddy without its data volume can
  burn the exact-identifier limit (5 per 7 days). Back up `caddydata` or use the
  staging CA while testing.
- **Cloudflare Tunnel.** Free, but adds a third party in the path and requires a
  domain on Cloudflare for named tunnels. Quick Tunnels are ephemeral.
- **FCM.** Free, but delivery is not guaranteed and depends on Google, the
  device's Play services, and the app's notification permission.
- **No HA.** PostgreSQL, Redis, RabbitMQ and every service are single-instance.
  A host reboot is downtime. The systemd unit and `restart: unless-stopped`
  recover containers, not data.
- **Backups are only as good as the drill.** Run `restore.sh` monthly and keep
  one encrypted copy outside Oracle.

---

## 10. Capacity and tuning

The stack targets 2 OCPU / 12 GB:

| Component | Approx. steady memory |
| --- | --- |
| Ubuntu + Docker | 0.7–1.2 GB |
| PostgreSQL | 0.4–1.0 GB |
| RabbitMQ | 0.2–0.5 GB |
| Redis | 30–100 MB |
| 7 × .NET services | 1.2–2.5 GB total (workstation GC) |
| Valhalla (tiles mmap) | 1.0–2.0 GB |
| Caddy | 30–80 MB |
| Headroom/OS cache | remainder |

The installer adds 4 GB swap so image builds and Valhalla tile generation do not
OOM. If the VM is tight:

- Build images on a larger machine and `docker save | ssh docker load`, or push
  to a free private registry and pull on the VM.
- Reduce `shared_buffers` in `compose.yaml` (currently 256 MB).
- Do not run Grafana/Prometheus on the same VM.
- Keep Valhalla tiles on the boot volume; 1.1 GB tiles + 319 MB PBF is expected.
- Prune old images: `docker image prune -f` after a verified rollout.

Disk budget for a 100 GB boot volume: OS ~8 GB, images ~6–10 GB, PostgreSQL
1–5 GB, Valhalla ~1.5 GB, backups 5–20 GB, logs ~1 GB. Stay under 200 GB total
if you add a block volume.

---

## 11. Troubleshooting

| Symptom | Likely cause / fix |
| --- | --- |
| `toi-prod` fails at `config --quiet` | Missing required env value. Run `docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml config` and read the first error. |
| Caddy exits: `open /run/toi/tls/server-chain.crt` | TLS files missing. Run the installer or create `${TOI_TLS_DIR}/caddy/server-chain.crt` + `server.key`. |
| Gateway returns `503 ROUTING_NOT_CONFIGURED` | `Routing__ValhallaBaseUrl` must be `https://tls:8450` in Production; Valhalla must be running. |
| `503 DEPENDENCY_UNAVAILABLE` on `/rides` | Caddy internal TLS or Trip/Driver/Matching unavailable; check `docker compose logs caddy trip driver matching`. |
| Services crash with `Authority transport requires HTTPS` | An authority URL was changed to `http://`. Use `https://tls:844x` only. |
| Notification crash-loops on FCM | No service-account JSON. Set `NOTIFICATION_MESSAGING_ENABLED=false` or install the JSON at `/opt/toi/secrets/fcm/service-account.json` (0600). |
| Let's Encrypt fails | DNS not pointing at the VM, 80/443 blocked by OCI Security List or host iptables, or rate limit hit. Check `docker compose logs caddy`. |
| DuckDNS not resolving | Run the update URL manually; check the token and `duckdns.token`. |
| Valhalla fails to start with a write error | The tiles are mounted read-only. If your image needs a writable `/data`, change `:ro` to `:rw` in `deploy/prod/compose.yaml`; the service should only read tiles. |
| PostgreSQL init did not create roles | The init script runs only on an empty `pgdata` volume. Do not delete the volume on a live pilot. |
| Restore drill fails `no public tables` | The dump may be for a different database name or the archive is corrupt; verify SHA256SUMS. |
| Out of memory during build | Ensure swap is active (`swapon --show`), build sequentially, or build off-host. |

---

## 12. Pre-pilot checklist

- [ ] Oracle A1 2 OCPU/12 GB, Ubuntu 24.04, 100 GB boot, public IPv4.
- [ ] OCI Security List 80/443 from `0.0.0.0/0`; SSH 22 restricted.
- [ ] DuckDNS points at the VM; `curl` update works.
- [ ] `deploy/prod/.env.prod` mode 0600, all placeholders replaced.
- [ ] `IDENTITY_AUTH_SIGNING_KEY` >= 32 bytes, unique, backed up offline.
- [ ] Internal CA and `SAN DNS:tls` certificate generated; backend trust bundle
      includes public roots.
- [ ] Valhalla `/status` works inside the app network; 8002 not published.
- [ ] `docker compose config --quiet` passes.
- [ ] `caddy validate` passes (if Caddy is installed locally/on the VM).
- [ ] First backup completed; `restore.sh` drill passed.
- [ ] `healthcheck.sh` exits 0; Uptime Kuma push (optional) is green.
- [ ] FCM service account installed or push intentionally disabled.
- [ ] Android APK built with the public gateway/identity URLs, not loopback.
- [ ] No secrets in git: `git status --ignored` shows `.env.prod` ignored.
- [ ] Rollback tag and previous image recorded.
