using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text.Json;
using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Driver.Tests;

/// <summary>
/// E01 (B-W13-01): the canonical same-Driver contention curve over real
/// PostgreSQL. N callers race one AVAILABLE row with distinct reservations and
/// the same expected version; the Driver row lock plus the exact reservation
/// history decide one winner, and every loser receives a typed business
/// conflict. Not a matching-attempt experiment: the Matching ledger is not
/// involved at this layer.
///
/// Serialized collection: wall-clock percentiles are only meaningful when no
/// other test collection is competing for the same host CPU.
/// </summary>
[CollectionDefinition(Name, DisableParallelization = true)]
public sealed class DriverPerformanceCollection : ICollectionFixture<DriverPostgresFixture>
{
    public const string Name = "driver-performance";
}

[Collection(DriverPerformanceCollection.Name)]
public sealed class ContentionCurveTests(DriverPostgresFixture pg)
{
    private const int Repetitions = 3;
    private static readonly int[] Levels = [1, 10, 25, 50, 100];
    private static readonly JsonSerializerOptions Json = new() { WriteIndented = true };

    [Fact]
    [Trait("Category", "Performance")]
    public async Task E01_ContentionCurve_ExactlyOneWinner_AtEveryLevel()
    {
        var options = pg.PgOptions();
        var evidenceDir = Environment.GetEnvironmentVariable("W13_EVIDENCE_DIR");
        if (!string.IsNullOrWhiteSpace(evidenceDir))
            Directory.CreateDirectory(Path.Combine(evidenceDir, "contention", "raw-results"));
        var postgresVersion = await ReadPostgresVersionAsync(options);
        var metadata = Metadata(postgresVersion);
        var violations = new List<string>();

        foreach (var level in Levels)
        {
            for (var repetition = 1; repetition <= Repetitions; repetition++)
            {
                var driver = $"contention-{level:D3}-{repetition}-{Guid.NewGuid():N}";
                await DriverSeed.SeedAvailableAsync(options, driver, 0);
                var service = DriverBuilders.Service(options);
                var start = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
                var calls = Enumerable.Range(0, level).Select(ordinal => Task.Run(async () =>
                {
                    var trip = Guid.NewGuid();
                    var reservation = Guid.NewGuid();
                    await start.Task;
                    var stopwatch = Stopwatch.StartNew();
                    ReserveDriverOutcome outcome;
                    try
                    {
                        outcome = await service.ReserveAsync(
                            DriverBuilders.Reserve(driver, trip, reservation, 0));
                    }
                    catch (Exception ex)
                    {
                        stopwatch.Stop();
                        return new Call(ordinal, "EXCEPTION:" + ex.GetType().Name, null, trip, reservation,
                            stopwatch.Elapsed.TotalMilliseconds);
                    }
                    stopwatch.Stop();
                    return new Call(ordinal, OutcomeToken(outcome), ReasonToken(outcome), trip, reservation,
                        stopwatch.Elapsed.TotalMilliseconds);
                })).ToArray();
                start.SetResult();
                var results = await Task.WhenAll(calls);

                await using var db = new DriverDbContext(options);
                var row = await db.Drivers.AsNoTracking().SingleAsync(d => d.DriverId == driver);
                var history = await db.ReservationHistory.AsNoTracking()
                    .Where(h => h.DriverId == driver).ToListAsync();
                var winners = results.Where(r => r.Result is "reserved").ToList();
                var conflicts = results.Where(r => r.Result is "definitively-rejected").ToList();

                if (winners.Count != 1)
                    violations.Add($"N={level} rep={repetition}: winners={winners.Count}, expected 1.");
                if (conflicts.Count != level - 1)
                    violations.Add($"N={level} rep={repetition}: conflicts={conflicts.Count}, expected {level - 1}.");
                if (row.Status != "RESERVED")
                    violations.Add($"N={level} rep={repetition}: Driver status={row.Status}, expected RESERVED.");
                if (winners.Count == 1 && row.ReservationId != winners[0].ReservationId)
                    violations.Add($"N={level} rep={repetition}: current reservation differs from the winner.");
                if (history.Count != 1)
                    violations.Add($"N={level} rep={repetition}: history rows={history.Count}, expected 1.");
                if (history.Count == 1 && winners.Count == 1 && history[0].ReservationId != winners[0].ReservationId)
                    violations.Add($"N={level} rep={repetition}: history identity differs from the winner.");
                if (history.Count == 1 && (history[0].ReleasedAt is not null || history[0].CompletedAt is not null))
                    violations.Add($"N={level} rep={repetition}: winner history is not active.");
                if (results.Any(r => r.Result is not ("reserved" or "definitively-rejected")))
                    violations.Add($"N={level} rep={repetition}: unexpected outcome classes: " +
                        string.Join(',', results.Where(r => r.Result is not ("reserved" or "definitively-rejected"))
                            .Select(r => r.Result).Distinct()));

                var latencies = results.Select(r => r.DurationMs).OrderBy(x => x).ToArray();
                var record = new
                {
                    experiment = "E01-contention-curve",
                    level,
                    repetition,
                    seed = 0,
                    driverId = driver,
                    startedAtUtc = DateTimeOffset.UtcNow,
                    metadata,
                    outcomes = results.OrderBy(r => r.Ordinal).Select(r => new
                    {
                        r.Ordinal,
                        r.Result,
                        r.Reason,
                        r.TripId,
                        r.ReservationId,
                        r.DurationMs
                    }),
                    winnerReservationId = winners.Count == 1 ? winners[0].ReservationId : (Guid?)null,
                    winnerCount = winners.Count,
                    conflictCount = conflicts.Count,
                    p50Ms = Percentile(latencies, 50),
                    p95Ms = Percentile(latencies, 95),
                    database = new
                    {
                        driverStatus = row.Status,
                        driverVersion = row.Version,
                        currentReservationId = row.ReservationId,
                        historyRows = history.Count,
                        activeHistoryRows = history.Count(h => h.ReleasedAt is null && h.CompletedAt is null)
                    },
                    invariantViolations = violations.Where(v => v.StartsWith($"N={level} rep={repetition}:", StringComparison.Ordinal))
                };
                if (!string.IsNullOrWhiteSpace(evidenceDir))
                    await File.WriteAllTextAsync(
                        Path.Combine(evidenceDir, "contention", "raw-results", $"n{level:D3}-run{repetition}.json"),
                        JsonSerializer.Serialize(record, Json));
            }
        }

        Assert.Empty(violations);
    }

    private static string OutcomeToken(ReserveDriverOutcome outcome) => outcome switch
    {
        ReserveDriverOutcome.Reserved => "reserved",
        ReserveDriverOutcome.ReplaySuccess => "replay",
        ReserveDriverOutcome.DefinitivelyRejected => "definitively-rejected",
        ReserveDriverOutcome.DifferentReservationConflict => "different-reservation-conflict",
        ReserveDriverOutcome.VersionConflict => "version-conflict",
        ReserveDriverOutcome.NotAvailable => "not-available",
        ReserveDriverOutcome.NotFound => "not-found",
        ReserveDriverOutcome.ValidationFailure => "validation-failure",
        ReserveDriverOutcome.DependencyUnavailable => "dependency-unavailable",
        _ => "unclassified"
    };

    private static string? ReasonToken(ReserveDriverOutcome outcome) => outcome switch
    {
        ReserveDriverOutcome.DefinitivelyRejected rejected => rejected.Reason,
        ReserveDriverOutcome.DifferentReservationConflict conflict => conflict.Reason,
        ReserveDriverOutcome.NotAvailable notAvailable => notAvailable.Reason,
        _ => null
    };

    private static double Percentile(double[] sorted, double percentile)
    {
        if (sorted.Length == 0) return 0;
        var rank = (int)Math.Ceiling(percentile / 100d * sorted.Length) - 1;
        return sorted[Math.Clamp(rank, 0, sorted.Length - 1)];
    }

    private static async Task<string> ReadPostgresVersionAsync(DbContextOptions<DriverDbContext> options)
    {
        await using var db = new DriverDbContext(options);
        var conn = db.Database.GetDbConnection();
        await conn.OpenAsync();
        await using var command = conn.CreateCommand();
        command.CommandText = "SELECT version()";
        return (string?)await command.ExecuteScalarAsync() ?? "unknown";
    }

    private static object Metadata(string postgresVersion) => new
    {
        commit = Environment.GetEnvironmentVariable("W13_COMMIT") ?? "unknown",
        runtime = RuntimeInformation.FrameworkDescription,
        os = RuntimeInformation.OSDescription,
        processorCount = Environment.ProcessorCount,
        availableMemoryBytes = GC.GetGCMemoryInfo().TotalAvailableMemoryBytes,
        postgresVersion,
        testcontainers = "PostgreSql 18.6 (max_connections=300)",
        transport = "in-process application service over real PostgreSQL (no HTTP)"
    };

    private sealed record Call(int Ordinal, string Result, string? Reason, Guid TripId, Guid ReservationId,
        double DurationMs);
}
