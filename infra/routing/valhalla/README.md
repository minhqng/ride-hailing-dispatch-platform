# Valhalla routing (self-hosted)

TỚI uses Valhalla for route, ETA matrix and map-matching. The Android demo calls
`http://10.0.2.2:8002` from the emulator; production should put this behind the
backend gateway (auth, rate limit, cache) instead of exposing Valhalla directly.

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

## 3. Run

```bash
docker compose up -d
curl http://localhost:8002/status
```

`compose.yaml` publishes `8002` and bind-mounts `./data` (the same directory
used by the build commands above).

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
      {"lat":21.0287,"lon":105.8524},
      {"lat":21.0260,"lon":105.8490},
      {"lat":21.0313,"lon":105.8128}
    ],
    "costing":"auto",
    "shape_match":"map_snap"
  }'
```

Available actions on this image (`/status`):
`route`, `locate`, `sources_to_targets`, `optimized_route`, `isochrone`,
`trace_route`, `trace_attributes`, `height`, `expansion`, `centroid`, `tile`.

## 5. Demo / production notes

- **Demo:** Android emulator uses `http://10.0.2.2:8002`; keep the WSL Docker
  daemon and container running. The app falls back to the bundled polyline if
  routing is unavailable.
- **Production:** proxy through the gateway, add auth/rate limits, cache by
  origin/destination, and monitor p95 latency. Do not ship the public port.
- Costing profiles: `auto` for cars; add `motorcycle` if Xe máy needs its own
  routes. Vietnam OSM extract does not include live traffic; traffic-aware ETA
  needs a separate feed.
- The current service is local-only; no TLS, auth or SLA.
