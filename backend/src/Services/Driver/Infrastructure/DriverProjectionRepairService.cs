using Driver.Domain;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using StackExchange.Redis;

namespace Driver.Infrastructure;

/// <summary>
/// Rebuilds the derived Redis projection from PostgreSQL truth (B-W04-06).
///
/// PostgreSQL is authoritative; Redis is a rebuildable projection. A Redis
/// restart, flush or a degraded live write can leave the candidate GEO set
/// (`driver:candidates`) or a driver metadata hash missing while the Driver
/// row still says AVAILABLE, which makes matching silently see no candidates.
///
/// This service runs once shortly after startup and then periodically. It
/// compares each dispatchable row with its projection and rebuilds only the
/// rows that disagree with PostgreSQL. It never invents state: status,
/// version, coordinates and session epoch all come from the authoritative row,
/// and a location older than <see cref="LocationFreshness"/> is never indexed
/// as a candidate (fail-closed: no false candidate). The live location path
/// keeps ownership of every row whose projection already agrees.
/// </summary>
public sealed class DriverProjectionRepairService(
    IServiceScopeFactory scopes,
    DriverProjectionUpdater updater,
    IConnectionMultiplexer redis,
    ILogger<DriverProjectionRepairService> logger) : BackgroundService
{
    private static readonly TimeSpan StartupDelay = TimeSpan.FromSeconds(5);
    private static readonly TimeSpan Interval = TimeSpan.FromMinutes(1);

    /// <summary>
    /// A location older than this is not indexed as a candidate. Matching
    /// already rejects stale candidates, so indexing them would only add
    /// false members.
    /// </summary>
    public static readonly TimeSpan LocationFreshness = TimeSpan.FromMinutes(5);

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        // Load the function library up front so live updates succeed on a
        // freshly started Redis even before the first repair pass.
        try
        {
            await Task.Delay(StartupDelay, stoppingToken).ConfigureAwait(false);
            await updater.EnsureFunctionAsync(stoppingToken).ConfigureAwait(false);
            await updater.EnsureStatusLocationFunctionAsync(stoppingToken).ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
            return;
        }
        catch (Exception ex)
        {
            logger.LogWarning(ex, "Driver projection function load failed; repair will retry.");
        }

        while (!stoppingToken.IsCancellationRequested)
        {
            try
            {
                await RepairAsync(stoppingToken).ConfigureAwait(false);
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
            {
                return;
            }
            catch (Exception ex)
            {
                logger.LogWarning(ex, "Driver projection repair failed; will retry.");
            }

            try
            {
                await Task.Delay(Interval, stoppingToken).ConfigureAwait(false);
            }
            catch (OperationCanceledException)
            {
                return;
            }
        }
    }

    private async Task RepairAsync(CancellationToken ct)
    {
        using var scope = scopes.CreateScope();
        var db = scope.ServiceProvider.GetRequiredService<DriverDbContext>();

        var rows = await db.Drivers
            .AsNoTracking()
            .Where(d => d.LocationLat != null &&
                        d.LocationLon != null &&
                        d.LocationCapturedAt != null &&
                        (d.Status == DriverRowStatuses.Available ||
                         d.Status == DriverRowStatuses.Reserved ||
                         d.Status == DriverRowStatuses.OnTrip))
            .Select(d => new
            {
                d.DriverId,
                d.Status,
                d.Version,
                d.SessionEpoch,
                d.LifecycleSessionId,
                d.LocationLat,
                d.LocationLon,
                d.LocationCapturedAt,
                d.LocationSequenceNo,
                d.LocationMessageId
            })
            .ToListAsync(ct)
            .ConfigureAwait(false);

        if (rows.Count == 0)
            return;

        var database = redis.GetDatabase();
        var geoKey = (RedisKey)RedisProjectionFunction.CandidatesGeoKey;
        var now = DateTime.UtcNow;
        var repaired = 0;
        var skipped = 0;

        foreach (var row in rows)
        {
            ct.ThrowIfCancellationRequested();

            var metaKey = (RedisKey)RedisProjectionFunction.MetaKey(row.DriverId);
            var storedStatus = await database
                .HashGetAsync(metaKey, "derivedStatus")
                .ConfigureAwait(false);
            var storedVersion = await database
                .HashGetAsync(metaKey, "aggregateVersion")
                .ConfigureAwait(false);
            var storedEpoch = await database
                .HashGetAsync(metaKey, "sessionEpoch")
                .ConfigureAwait(false);
            var indexed = await database
                .GeoPositionAsync(geoKey, row.DriverId)
                .ConfigureAwait(false) is not null;

            var statusMatches = storedStatus.HasValue &&
                                storedStatus.ToString() == row.Status;
            var versionMatches = storedVersion.HasValue &&
                                 int.TryParse(storedVersion.ToString(), out var parsed) &&
                                 parsed == row.Version;
            // A projection holding a newer session epoch than PostgreSQL
            // rejects every subsequent location update as stale and silently
            // stops indexing the driver, so an epoch that disagrees is rebuilt.
            var epochMatches = storedEpoch.HasValue &&
                               long.TryParse(storedEpoch.ToString(), out var storedEpochValue) &&
                               storedEpochValue == row.SessionEpoch;
            // AVAILABLE is the only dispatchable state; RESERVED/ON_TRIP must
            // never be offered another ride, so they must not be in the set.
            var geoMatches = row.Status == DriverRowStatuses.Available
                ? indexed
                : !indexed;

            if (statusMatches && versionMatches && epochMatches && geoMatches)
            {
                skipped++;
                continue;
            }

            var capturedAt = row.LocationCapturedAt!.Value;
            if (capturedAt.Kind == DateTimeKind.Unspecified)
                capturedAt = DateTime.SpecifyKind(capturedAt, DateTimeKind.Utc);

            if (!statusMatches || !versionMatches || !epochMatches)
            {
                // A projection that disagrees with PostgreSQL is stale derived
                // state: drop it and rewrite from the authoritative row instead
                // of trying to reconcile a version the database never had.
                await database.KeyDeleteAsync(metaKey).ConfigureAwait(false);
            }

            await database.HashSetAsync(metaKey, new HashEntry[]
            {
                new("projectionAuthority", RedisProjectionFunction.AuthorityDomain),
                new("derivedStatus", row.Status),
                new("aggregateVersion", row.Version),
                new("capturedAt", capturedAt.ToString("o")),
                new("deviceSessionId", row.LifecycleSessionId ?? "projection-repair"),
                new("sequenceNo", row.LocationSequenceNo ?? 0),
                new("lastLocationMessageId",
                    row.LocationMessageId ?? $"projection-repair:{row.DriverId}"),
                new("sessionEpoch", row.SessionEpoch),
            }).ConfigureAwait(false);

            var fresh = now - capturedAt <= LocationFreshness;
            if (row.Status == DriverRowStatuses.Available && fresh)
            {
                await database.GeoAddAsync(
                    geoKey,
                    new GeoEntry(row.LocationLon!.Value, row.LocationLat!.Value, row.DriverId))
                    .ConfigureAwait(false);
            }
            else
            {
                await database.SortedSetRemoveAsync(geoKey, row.DriverId)
                    .ConfigureAwait(false);
            }

            repaired++;
        }

        if (repaired > 0)
        {
            logger.LogInformation(
                "Driver projection repair rebuilt {Repaired} of {Total} projection(s); {Skipped} already correct.",
                repaired, rows.Count, skipped);
        }
    }
}
