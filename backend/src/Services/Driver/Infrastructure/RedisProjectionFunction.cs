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
    // v4 fences delayed ON_TRIP locations after completion under a distinct
    // library identity; existing v3 libraries are never replaced. A v1 row lacks
    // the PostgreSQL authority-domain marker and is rejected until the
    // coordinated deployment cutover rebuilds it; numeric versions from the
    // former Redis lifecycle must never be compared with PostgreSQL versions.
    public const string LibraryName = "driver_projection_v4";
    public const string FunctionName = "update_driver_projection_v4";
    public const string StatusFunctionName = "update_driver_status_v4";
    public const string SessionFunctionName = "fence_driver_session_v4";
    public const string AuthorityDomain = "postgres-v1";

    // Availability restore keeps the existing v4 library untouched (Redis never
    // replaces an already-loaded library). Release/completion transitions use
    // this function to re-index the last authoritative position at the exact
    // new status revision; the location hash itself is not rewritten, so
    // matching freshness still bounds eligibility by the real capturedAt.
    public const string StatusLocationLibraryName = "driver_projection_status_location_v1";
    public const string StatusLocationFunctionName = "update_driver_status_with_location_v1";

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
    public const int DegradedLegacyAuthorityDomain = -4;

    public const string LibrarySource = """
        #!lua name=driver_projection_v4
        -- Epochs are decimal int64 strings: Lua doubles cannot safely compare
        -- the entire PostgreSQL bigint range.
        local function epoch_less(a, b)
          if #a ~= #b then return #a < #b end
          return a < b
        end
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
          local stored_domain = redis.call('HGET', keys[1], 'projectionAuthority')
          local epoch = args[10] or '0'
          local stored_epoch = redis.call('HGET', keys[1], 'sessionEpoch') or '0'
          if not string.match(epoch, '^%d+$') or not string.match(stored_epoch, '^%d+$') then return -3 end
          if epoch_less(epoch, stored_epoch) then return 0 end
          local has_row = stored_status ~= false
          -- A row produced by the legacy Redis-authoritative writer has no
          -- domain marker. Do not compare its numeric version to a PostgreSQL
          -- version or partially overwrite it: deployment must quiesce and
          -- invalidate/rebuild the old projection first.
          if has_row and stored_domain ~= 'postgres-v1' then
            return -4
          end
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
          if epoch_less(stored_epoch, epoch) or stored_sess == false then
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
          -- A location command can create GEO eligibility only for the exact
          -- authoritative state revision it observed. This blocks an old
          -- location replay from making a later AVAILABLE-after-release/completion state
          -- eligible merely because its session/sequence looks newer.
          if final_status == 'AVAILABLE' and (status ~= 'AVAILABLE' or ver ~= tonumber(final_ver)) then
            return 0
          end
          if (not apply_state) and (not apply_loc) then
            return 0
          end
          redis.call('HSET', keys[1],
            'sessionEpoch', epoch,
            'projectionAuthority', 'postgres-v1',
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
        -- Status-only post-commit projection. It accepts only Driver id
        -- (ARGS[3]), authoritative status and authoritative version; no GPS
        -- coordinate is invented. A new AVAILABLE state removes GEO and waits
        -- for a later fresh location function call at the same revision.
        local function update_driver_status(keys, args)
          if #keys ~= 2 or #args ~= 3 then
            return -2
          end
          local ver = tonumber(args[1])
          local status = args[2]
          if ver == nil or ver < 0 or args[3] == nil or args[3] == '' then
            return -2
          end
          if status ~= 'AVAILABLE' and status ~= 'OFFLINE'
              and status ~= 'RESERVED' and status ~= 'ON_TRIP' then
            return -2
          end
          local meta_type = redis.call('TYPE', keys[1]).ok
          local geo_type = redis.call('TYPE', keys[2]).ok
          if (meta_type ~= 'none' and meta_type ~= 'hash')
              or (geo_type ~= 'none' and geo_type ~= 'zset') then
            return -1
          end
          local stored_status = redis.call('HGET', keys[1], 'derivedStatus')
          local stored_domain = redis.call('HGET', keys[1], 'projectionAuthority')
          if stored_status ~= false and stored_domain ~= 'postgres-v1' then
            return -4
          end
          local stored_ver_raw = redis.call('HGET', keys[1], 'aggregateVersion')
          local stored_ver = tonumber(stored_ver_raw or '0')
          if stored_status ~= false and stored_ver == nil then
            return -3
          end
          -- Equal versions are idempotent and leave any later fresh location
          -- intact. Only a new authoritative version may remove eligibility.
          if stored_status ~= false and ver <= stored_ver then
            return 0
          end
          redis.call('HSET', keys[1],
            'projectionAuthority', 'postgres-v1',
            'derivedStatus', status,
            'aggregateVersion', args[1])
          redis.call('ZREM', keys[2], args[3])
          return 1
        end
        local function fence_driver_session(keys, args)
          if #keys ~= 2 or #args ~= 2 or not string.match(args[1], '^%d+$') then return -2 end
          local mt = redis.call('TYPE', keys[1]).ok
          local gt = redis.call('TYPE', keys[2]).ok
          if (mt ~= 'none' and mt ~= 'hash') or (gt ~= 'none' and gt ~= 'zset') then return -1 end
          local prior = redis.call('HGET', keys[1], 'sessionEpoch') or '0'
          if not string.match(prior, '^%d+$') then return -3 end
          if not epoch_less(prior, args[1]) then return 0 end
          redis.call('HSET', keys[1], 'sessionEpoch', args[1])
          redis.call('HDEL', keys[1], 'capturedAt', 'deviceSessionId', 'sequenceNo', 'lastLocationMessageId')
          redis.call('ZREM', keys[2], args[2])
          return 1
        end
        redis.register_function('update_driver_projection_v4', update_driver_projection)
        redis.register_function('update_driver_status_v4', update_driver_status)
        redis.register_function('fence_driver_session_v4', fence_driver_session)
        """;

    public const string StatusLocationLibrarySource = """
        #!lua name=driver_projection_status_location_v1
        -- Atomic availability restore at an exact authoritative revision.
        -- KEYS[1] metadata hash, KEYS[2] candidate GEO zset.
        -- ARGS: 1 aggregateVersion, 2 derivedStatus, 3 member (driverId),
        -- 4 latitude, 5 longitude.
        --
        -- The caller supplies the last Driver-authoritative position, never an
        -- invented coordinate. Only the status/version metadata is advanced;
        -- capturedAt/deviceSessionId/sequenceNo stay untouched so Matching's
        -- freshness check still uses the real sample time. Equal-version replay
        -- repairs missing GEO membership for an already-AVAILABLE revision.
        local function update_driver_status_with_location(keys, args)
          if #keys ~= 2 or #args ~= 5 then
            return -2
          end
          local ver = tonumber(args[1])
          local status = args[2]
          local lat = tonumber(args[4])
          local lon = tonumber(args[5])
          if ver == nil or ver < 0 or args[3] == nil or args[3] == '' or lat == nil or lon == nil then
            return -2
          end
          if status ~= 'AVAILABLE' and status ~= 'OFFLINE'
              and status ~= 'RESERVED' and status ~= 'ON_TRIP' then
            return -2
          end
          local meta_type = redis.call('TYPE', keys[1]).ok
          local geo_type = redis.call('TYPE', keys[2]).ok
          if (meta_type ~= 'none' and meta_type ~= 'hash')
              or (geo_type ~= 'none' and geo_type ~= 'zset') then
            return -1
          end
          local stored_status = redis.call('HGET', keys[1], 'derivedStatus')
          local stored_domain = redis.call('HGET', keys[1], 'projectionAuthority')
          -- Restore is only possible from an existing PostgreSQL-authority row;
          -- never synthesize a projection row from a stale location alone.
          if stored_status == false or stored_domain ~= 'postgres-v1' then
            if stored_status ~= false then return -4 end
            return 0
          end
          local stored_ver = tonumber(redis.call('HGET', keys[1], 'aggregateVersion') or '0')
          if stored_ver == nil then
            return -3
          end
          if ver < stored_ver then
            return 0
          end
          if ver == stored_ver and not (status == 'AVAILABLE' and stored_status == 'AVAILABLE') then
            return 0
          end
          if ver > stored_ver then
            redis.call('HSET', keys[1],
              'projectionAuthority', 'postgres-v1',
              'derivedStatus', status,
              'aggregateVersion', args[1])
          end
          local indexable = lon >= -180 and lon <= 180
              and lat >= -85.05112878 and lat <= 85.05112878
          if status == 'AVAILABLE' and indexable then
            redis.call('GEOADD', keys[2], lon, lat, args[3])
            return 1
          end
          redis.call('ZREM', keys[2], args[3])
          if status == 'AVAILABLE' then
            return 2
          end
          return 1
        end
        redis.register_function('update_driver_status_with_location_v1', update_driver_status_with_location)
        """;
}
