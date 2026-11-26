# Valhalla routing (self-hosted)

TỚI uses Valhalla for route, ETA matrix and map-matching. The Android demo calls
the authenticated Gateway `/routing` path; the Gateway reaches Valhalla at
`http://valhalla:8002` on the integration network. The local Windows script also
publishes `http://localhost:8002` for direct smoke tests. Production must put
this behind the backend gateway (auth, rate limit, cache) instead of exposing
Valhalla directly.

## 1. Data

The tile set is built from the Geofabrik Vietnam extract (about 319 MB):

```bash
mkdir -p data
curl -L --retry 3 \
  -o data/vietnam-latest.osm.pbf \
  https://download.geofabrik.de/asia/vietnam/vietnam-latest.osm.pbf
```

The built tiles are around 1.1 GB. Neither the PBF nor the tiles are committed.

## 2. Build tiles

```bash
docker run --rm -v "$PWD/data:/data" --entrypoint sh \
  ghcr.io/valhalla/valhalla-scripted:latest -lc \
  "valhalla_build_config \
     --mjolnir-tile-dir /data/tiles \
     --mjolnir-concurrency 2 \
     --mjolnir-admin /data/admin.sqlite \
     -o /data/config/valhalla.json"

docker run --rm -v "$PWD/data:/data" \
  --entrypoint valhalla_build_tiles \
  ghcr.io/valhalla/valhalla-scripted:latest \
  -c /data/config/valhalla.json /data/vietnam-latest.osm.pbf
```

On this Windows/WSL host the same files live in `/opt/valhalla` and the build
took 4m18s (258 s), producing 1.1 GB of tiles.

## 3. Run (Windows demo)

One command from the repository root:

```powershell
pwsh -NoProfile -File scripts/demo/start-valhalla.ps1
```

The script is idempotent. It starts the WSL distro `CodexDocker` and reuses the
existing `toi-valhalla` container, image and tile directory; it never rebuilds
tiles and never deletes containers or volumes. If the container is missing, it
runs the same image and host port as this directory's `compose.yaml`, with a
`/data` bind mount from `/opt/valhalla` (the WSL tile path used on this host).
If the image is missing it is pulled, but tiles are still not rebuilt.

```powershell
# read-only: container, port, mount, network alias and /status
pwsh -NoProfile -File scripts/demo/start-valhalla.ps1 -Status

# stop only the container; keep image, tiles and network attachment
pwsh -NoProfile -File scripts/demo/start-valhalla.ps1 -Stop
```

The script publishes `8002` on the host and, when the Docker network exists,
attaches the container to `ride-hailing-mobile-integration_default` with the
alias `valhalla`. That is what makes the Gateway setting
`Routing:ValhallaBaseUrl=http://valhalla:8002` resolve. The Gateway is not
recreated or restarted. After startup the script verifies `/status`, `/route`,
`/sources_to_targets` and `/trace_route` through Windows localhost and prints
only the HTTP code plus distance/time.

`compose.yaml` is an alternative for a Linux checkout; it publishes `8002` and
bind-mounts `./data`. On this Windows/WSL host the tiles are in `/opt/valhalla`,
which is why the script is the canonical demo entry point.

## 4. API examples

Route (Hồ Hoàn Kiếm → Lotte Center, Hà Nội):

```bash
curl -s -X POST http://localhost:8002/route \
  -H 'Content-Type: application/json' \
  -d '{
    "locations":[
      {"lat":21.0287,"lon":105.8524},
      {"lat":21.0313,"lon":105.8128}
    ],
    "costing":"auto",
    "units":"kilometers",
    "language":"vi-VN"
  }'
```

Verified response summary: `length 4.913 km`, `time 341.4 s`, encoded polyline6
shape plus maneuvers.

Matrix (driver → pickup):

```bash
curl -s -X POST http://localhost:8002/sources_to_targets \
  -H 'Content-Type: application/json' \
  -d '{
    "sources":[{"lat":21.0245,"lon":105.8490}],
    "targets":[{"lat":21.0287,"lon":105.8524}],
    "costing":"auto",
    "units":"kilometers"
  }'
```

Verified: `2.082 km`, `194 s`.

Map matching:

```bash
curl -s -X POST http://localhost:8002/trace_route \
  -H 'Content-Type: application/json' \
  -d '{
    "shape":[
      {"lat":21.028785,"lon":105.851395},
      {"lat":21.026021,"lon":105.851432},
      {"lat":21.026994,"lon":105.847959},
      {"lat":21.028283,"lon":105.843523},
      {"lat":21.030809,"lon":105.840546},
      {"lat":21.031626,"lon":105.836273},
      {"lat":21.032192,"lon":105.833286},
      {"lat":21.032626,"lon":105.829308},
      {"lat":21.031895,"lon":105.825780},
      {"lat":21.031203,"lon":105.819676},
      {"lat":21.031291,"lon":105.813611},
      {"lat":21.031322,"lon":105.812857}
    ],
    "costing":"auto",
    "shape_match":"map_snap"
  }'
```

The shape is sampled along the verified Hoàn Kiếm → Lotte route. Hand-picked
sparse points can fail with `442 No path could be found for input`; keep the
points dense and on the same drivable path. Verified: `4.568 km`, `313.4 s`.

Available actions on this image (`/status`):
`route`, `locate`, `sources_to_targets`, `optimized_route`, `isochrone`,
`trace_route`, `trace_attributes`, `height`, `transit_available`, `expansion`,
`centroid`, `status`, `tile`.

## 5. Demo / production notes

- **Demo (this host):** `scripts/demo/start-valhalla.ps1` is the supported
  entry point. It serves Windows localhost `http://127.0.0.1:8002` and the
  integration-network alias `http://valhalla:8002` for the Gateway. The Android
  emulator can still use the explicit local mode at `http://10.0.2.2:8002`; the
  normal path is Gateway `/routing` with the demo token. The app falls back to
  the bundled polyline if routing is unavailable.
- **Production:** do not use this Windows script, the direct host port or the
  integration network alias. Deploy Valhalla as an internal service, proxy it
  through the authenticated Gateway, add auth/rate limits, cache by
  origin/destination, and monitor p95 latency. Build and version tiles in a
  release pipeline instead of a developer host. Never publish `8002` publicly.
- Costing profiles: `auto` for cars; add `motorcycle` if Xe máy needs its own
  routes. Vietnam OSM extract does not include live traffic; traffic-aware ETA
  needs a separate feed.
- The current service is local-only; no TLS, auth or SLA.
