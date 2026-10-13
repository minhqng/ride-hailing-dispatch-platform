namespace Driver.Infrastructure;

/// <summary>
/// Atomic Redis projection function library (B-W04-06).
///
/// REAL REDIS FUNCTION (not script text): loaded once with FUNCTION LOAD,
/// invoked with FCALL. Redis executes each function call atomically — no
/// other client observes an intermediate metadata/GEO state — but atomicity
/// is NOT rollback: a runtime error after a write would leave a partial
/// projection. All deterministic failure checks (argument shape, key types,
/// stored-field shape, GEO indexability) therefore run BEFORE the first
/// write (RHI-025).
///
/// Derived-only projection (never Driver authority):
/// PostgreSQL/domain state stays authoritative; Redis may be deleted and
/// rebuilt later. Failure here degrades discovery, never Driver truth.
///
/// Two independent orderings (01 §10.4):
///   A. aggregateVersion — authoritative Driver-state revision.
///   B. location freshness — (deviceSessionId, sequenceNo, capturedAt).
/// Newer location never authorizes a state overwrite: on an equal or older
/// version the retained stored status wins and GEO membership follows the
/// retained status, while location metadata may still advance when it is
/// genuinely newer per the freshness ordering.
/// </summary>
public static class RedisProjectionFunction
{
    public const string LibraryName = "driver_projection_v1";
    public const string FunctionName = "update_driver_projection";

    /// <summary>
    /// B-owned key namespace. Only these two keys are ever touched.
    /// No key names are generated inside the function.
    /// </summary>
    public const string MetaKeyPrefix = "driver:projection";
    public const string CandidatesGeoKey = "driver:candidates";

    public static string MetaKey(string driverId) => $"{MetaKeyPrefix}:{driverId}";

    /// <summary>
    /// Redis GEO indexable latitude range (EPSG:900913 bounds, redis.io
    /// GEOADD docs). Domain validity (±90) is wider and stays authoritative;
    /// out-of-Redis-range points degrade the projection instead of failing
    /// the domain or writing false GEO membership.
    /// </summary>
    public const double GeoLatMin = -85.05112878;
    public const double GeoLatMax = 85.05112878;

    /// <summary>
    /// Function result codes. Mapped by <see cref="DriverProjectionUpdater"/>
    /// to Applied / IgnoredAsStale / Degraded.
    /// </summary>
    public const int Applied = 1;
    public const int MetadataAppliedGeoSkipped = 2;
    public const int IgnoredAsStale = 0;
    public const int RejectedNotAvailable = 3;
    public const int DegradedWrongType = -1;
    public const int DegradedBadArguments = -2;
    public const int DegradedCorruptMetadata = -3;

    public const string LibrarySource = """
        #!lua name=driver_projection_v1
        -- B-W04-06 atomic availability/location projection (derived only).
        -- KEYS[1] metadata hash, KEYS[2] candidate GEO zset. Both supplied
        -- explicitly by the caller; no key names are generated here.
        -- ARGS: 1 aggregateVersion, 2 derivedStatus, 3 capturedAt (ISO8601 UTC,
        -- fixed width so lexicographic order is chronological),
        -- 4 deviceSessionId, 5 sequenceNo, 6 lastLocationMessageId,
        -- 7 latitude, 8 longitude, 9 member (driverId).
        local function update_driver_projection(keys, args)
          if #keys ~= 2 then
            return redis.error_reply('KEYS_REQUIRED driver_projection_v1 expects 2 keys')
          end
          local ver = tonumber(args[1])
          local seq = tonumber(args[5])
          local lat = tonumber(args[7])
          local lon = tonumber(args[8])
          if ver == nil or seq == nil or lat == nil or lon == nil then
            return -2
          end
          if ver < 0 or seq < 0 then
            return -2
          end
          local status = args[2]
          if status ~= 'AVAILABLE' and status ~= 'OFFLINE'
              and status ~= 'RESERVED' and status ~= 'ON_TRIP' then
            return -2
          end
          -- TYPE preflight before any write: HSET/GEOADD on a wrong-type key
          -- would error, and anything written earlier would be left behind.
          local meta_type = redis.call('TYPE', keys[1]).ok
          if meta_type ~= 'none' and meta_type ~= 'hash' then
            return -1
          end
          local geo_type = redis.call('TYPE', keys[2]).ok
          if geo_type ~= 'none' and geo_type ~= 'zset' then
            return -1
          end
          -- Stored shape validation before any mutation. A corrupt numeric
          -- field degrades safely instead of erroring mid-update; a corrupt
          -- stored timestamp heals forward (timestamps are reorder metadata,
          -- never authority).
          local stored_ver_raw = redis.call('HGET', keys[1], 'aggregateVersion')
          local stored_status = redis.call('HGET', keys[1], 'derivedStatus')
          local stored_sess = redis.call('HGET', keys[1], 'deviceSessionId')
          local stored_seq_raw = redis.call('HGET', keys[1], 'sequenceNo')
          local stored_at = redis.call('HGET', keys[1], 'capturedAt')
          local stored_msg = redis.call('HGET', keys[1], 'lastLocationMessageId')
          local has_row = stored_status ~= false
          local stored_ver = tonumber(stored_ver_raw or '0')
          if has_row and stored_ver == nil then
            return -3
          end
          local stored_seq = tonumber(stored_seq_raw or '-1')
          if stored_seq == nil then
            return -3
          end
          if stored_at ~= false and not string.match(stored_at, '^%d%d%d%d%-%d%d%-%d%dT') then
            stored_at = false
          end
          -- Dimension A: Driver-state revision. Equal or older versions never
          -- overwrite the retained status (H1 guard).
          local apply_state = (not has_row) or (ver > stored_ver)
          local final_status
          local final_ver
          if apply_state then
            final_status = status
            final_ver = args[1]
          else
            final_status = stored_status
            final_ver = stored_ver_raw
          end
          -- Dimension B: location freshness, independent of the version guard.
          local incoming_at = args[3]
          local sess = args[4]
          local apply_loc
          if stored_sess == false then
            apply_loc = true
          elseif sess == stored_sess then
            if seq ~= stored_seq then
              apply_loc = seq > stored_seq
            else
              apply_loc = (stored_at == false) or (incoming_at > stored_at)
            end
          else
            apply_loc = (stored_at == false) or (incoming_at > stored_at)
          end
          -- F-02: location-type write (incoming AVAILABLE without a version
          -- advance) must never advance metadata or report APPLIED while the
          -- retained status is OFFLINE. A new location sample does not
          -- resurrect an OFFLINE Driver (01 section 10.4). Ensure GEO absent
          -- without HSET and report a distinct rejection so the HTTP layer
          -- returns 409 instead of a misleading APPLIED. A duplicate that
          -- would otherwise be stale stays 0 to preserve canonical replay.
          if status == 'AVAILABLE' and (not apply_state) and has_row and stored_status == 'OFFLINE' then
            redis.call('ZREM', keys[2], args[9])
            if apply_loc then
              return 3
            else
              return 0
            end
          end
          if (not apply_state) and (not apply_loc) then
            return 0
          end
          redis.call('HSET', keys[1],
            'derivedStatus', final_status,
            'aggregateVersion', final_ver,
            'capturedAt', apply_loc and incoming_at or (stored_at or incoming_at),
            'deviceSessionId', apply_loc and sess or (stored_sess or sess),
            'sequenceNo', apply_loc and args[5] or (stored_seq_raw or args[5]),
            'lastLocationMessageId', apply_loc and args[6] or (stored_msg or args[6]))
          -- GEO membership follows the RETAINED status, never the raw incoming
          -- status. An AVAILABLE member is indexed only with a freshly applied,
          -- Redis-indexable position; otherwise the member stays absent
          -- (fail-closed: never a false candidate, never a regressed position).
          local indexable = lon >= -180 and lon <= 180
              and lat >= -85.05112878 and lat <= 85.05112878
          if final_status == 'AVAILABLE' and apply_loc and indexable then
            redis.call('GEOADD', keys[2], lon, lat, args[9])
            return 1
          else
            redis.call('ZREM', keys[2], args[9])
            if final_status == 'AVAILABLE' then
              return 2
            end
            return 1
          end
        end
        redis.register_function('update_driver_projection', update_driver_projection)
        """;
}
