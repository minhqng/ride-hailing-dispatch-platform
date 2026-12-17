# Valhalla routing

Self-hosted Valhalla provides routes, ETA matrices and map matching from the
OpenStreetMap Vietnam extract. The app never calls Valhalla directly: Android
goes through the Gateway (`POST /routing/route`, `/sources_to_targets`,
`/trace_route`) and Trip calls it for quote route metrics. Both reach it at
`http://valhalla:8002` (`VALHALLA_BASE_URL`).

## 1. Download data

```bash
mkdir -p data
curl -L --retry 3 -o data/vietnam-latest.osm.pbf \
  https://download.geofabrik.de/asia/vietnam/vietnam-latest.osm.pbf
```

The extract is about 320 MB and the built tiles about 1.1 GB. Neither is
committed.

## 2. Build tiles

```bash
docker run --rm -v "$PWD/data:/data" --entrypoint sh \
  ghcr.io/valhalla/valhalla-scripted:latest -lc \
  "valhalla_build_config --mjolnir-tile-dir /data/tiles --mjolnir-concurrency 2 \
     --mjolnir-admin /data/admin.sqlite -o /data/config/valhalla.json"

docker run --rm -v "$PWD/data:/data" --entrypoint valhalla_build_tiles \
  ghcr.io/valhalla/valhalla-scripted:latest \
  -c /data/config/valhalla.json /data/vietnam-latest.osm.pbf
```

A build takes a few minutes on a 2-core machine.

## 3. Run

**Linux / any Docker host:** from this directory, `docker compose up -d` starts
container `toi-valhalla` with `./data` mounted and port 8002 published. Attach it
to the integration network so the Gateway and Trip can resolve `valhalla`:

```bash
docker network connect --alias valhalla ride-hailing-mobile-integration_default toi-valhalla
```

**Windows demo host:** build the tiles into `/opt/valhalla` inside the WSL
distro, then from the repository root:

```powershell
pwsh -NoProfile -File scripts/demo/start-valhalla.ps1          # start or reuse
pwsh -NoProfile -File scripts/demo/start-valhalla.ps1 -Status  # read-only check
pwsh -NoProfile -File scripts/demo/start-valhalla.ps1 -Stop    # stop container only
```

The script (default distro `Ubuntu-24.04`, override with `-WslDistro`;
`-DataPath` defaults to `/opt/valhalla`) reuses `toi-valhalla` or creates it,
publishes 8002, attaches it to `ride-hailing-mobile-integration_default` with
alias `valhalla`, then checks `/status`, `/route`, `/sources_to_targets` and
`/trace_route`. It never rebuilds tiles or deletes containers and volumes.

**Production:** `deploy/prod/compose.yaml` runs Valhalla on the internal `app`
network; `scripts/deploy/install-oracle-free.sh` downloads the extract and builds
the tiles.

## 4. Quick checks

```bash
# Route: Hồ Hoàn Kiếm → Lotte Center
curl -s -X POST http://localhost:8002/route -H 'Content-Type: application/json' \
  -d '{"locations":[{"lat":21.0287,"lon":105.8524},{"lat":21.0313,"lon":105.8128}],
       "costing":"auto","units":"kilometers","language":"vi-VN"}'

# Matrix: driver → pickup
curl -s -X POST http://localhost:8002/sources_to_targets -H 'Content-Type: application/json' \
  -d '{"sources":[{"lat":21.0245,"lon":105.8490}],"targets":[{"lat":21.0287,"lon":105.8524}],
       "costing":"auto","units":"kilometers"}'
```

`trace_route` needs dense points along one drivable path; sparse hand-picked
points fail with `442 No path could be found for input`.

## Notes

- Costing: `motorcycle` for `MOTORBIKE`, `auto` for cars.
- The OSM extract has no live traffic; ETAs are free-flow estimates.
- Never publish port 8002 publicly; access goes through the Gateway, which adds
  authentication, a body limit and a response cache.
