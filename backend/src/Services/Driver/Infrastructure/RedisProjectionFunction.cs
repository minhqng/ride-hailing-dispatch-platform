namespace Driver.Infrastructure;

/// <summary>
/// Atomic Redis projection script (B-W04-06). PROVISIONAL: key names + arg order
/// are executable detail needing C review. Semantics frozen: version/freshness
/// guard first, then single atomic metadata + GEO membership mutation.
/// Client-side HGET→HSET→GEOADD sequence is forbidden (half-update risk).
/// Real execution blocked until Redis client package approved (owner C).
/// </summary>
public static class RedisProjectionFunction
{
    public const string Script = """
        local ver = tonumber(ARGV[1])
        local stored = tonumber(redis.call('HGET', KEYS[1], 'aggregateVersion') or '0')
        if ver <= stored then return 0 end
        local seq = tonumber(ARGV[6])
        local storedSeq = tonumber(redis.call('HGET', KEYS[1], 'sequenceNo') or '-1')
        local sess = ARGV[5]
        local storedSess = redis.call('HGET', KEYS[1], 'deviceSessionId')
        if sess == storedSess and seq <= storedSeq then return 0 end
        redis.call('HSET', KEYS[1],
          'derivedStatus', ARGV[2],
          'aggregateVersion', ARGV[1],
          'capturedAt', ARGV[3],
          'deviceSessionId', ARGV[4],
          'sequenceNo', ARGV[6],
          'lastLocationMessageId', ARGV[7])
        if ARGV[2] == 'AVAILABLE' then
          redis.call('GEOADD', KEYS[2], ARGV[9], ARGV[8], ARGV[10])
        else
          redis.call('ZREM', KEYS[2], ARGV[10])
        end
        return 1
        """;
}
