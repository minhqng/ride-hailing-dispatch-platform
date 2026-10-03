namespace Driver.Infrastructure;

/// <summary>
/// Atomic Redis projection script (B-W04-06). PROVISIONAL: key names + arg order
/// are executable detail needing C review. Semantics frozen: version/freshness
/// guard first, then single atomic metadata + GEO membership mutation.
/// Client-side HGET→HSET→GEOADD sequence is forbidden (half-update risk).
/// Real execution blocked until Redis client package approved (owner C).
///
/// ARGV contract (frozen here, needs C sign-off):
/// [1]=aggregateVersion [2]=derivedStatus [3]=capturedAt ISO8601 UTC
/// [4]=deviceSessionId [5]=sequenceNo [6]=lastLocationMessageId
/// [7]=lat [8]=lon [9]=member(driverId).
/// ISO8601 UTC with fixed format compares lexicographically = chronological.
/// </summary>
public static class RedisProjectionFunction
{
    public const string Script = """
        local ver = tonumber(ARGV[1])
        local storedVer = tonumber(redis.call('HGET', KEYS[1], 'aggregateVersion') or '0')
        if ver <= storedVer then return 0 end
        local incomingAt = ARGV[3]
        local sess = ARGV[4]
        local seq = tonumber(ARGV[5])
        local storedSess = redis.call('HGET', KEYS[1], 'deviceSessionId')
        local storedSeq = tonumber(redis.call('HGET', KEYS[1], 'sequenceNo') or '-1')
        local storedAt = redis.call('HGET', KEYS[1], 'capturedAt')
        if storedSess and sess == storedSess then
          if seq < storedSeq then return 0 end
          if seq == storedSeq and storedAt and not (incomingAt > storedAt) then return 0 end
        else
          if storedAt and not (incomingAt > storedAt) then return 0 end
        end
        redis.call('HSET', KEYS[1],
          'derivedStatus', ARGV[2],
          'aggregateVersion', ARGV[1],
          'capturedAt', ARGV[3],
          'deviceSessionId', ARGV[4],
          'sequenceNo', ARGV[5],
          'lastLocationMessageId', ARGV[6])
        if ARGV[2] == 'AVAILABLE' then
          redis.call('GEOADD', KEYS[2], ARGV[8], ARGV[7], ARGV[9])
        else
          redis.call('ZREM', KEYS[2], ARGV[9])
        end
        return 1
        """;
}
