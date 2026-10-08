using Matching.Domain;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Testcontainers.PostgreSql;

namespace Matching.Tests;

// Shared PostgreSQL container for all Slice-2 Matching integration tests.
// One container per test run (not per test): tests use disjoint deterministic
// trip ids and xUnit serializes collection members.
[CollectionDefinition(Name)]
public sealed class MatchingPostgresCollection : ICollectionFixture<MatchingPostgresFixture>
{
    public const string Name = "matching-postgres";
}

public sealed class MatchingPostgresFixture : IAsyncLifetime
{
    // Tracks the project's PostgreSQL major line (compose postgres:18.6);
    // never `latest`. Credentials are ephemeral test-only values for the
    // throwaway container, not real secrets.
    private readonly PostgreSqlContainer _container = new PostgreSqlBuilder("postgres:18.6")
        .WithDatabase("matching_db")
        .WithUsername("matching_app")
        .WithPassword("matching-test-only")
        .Build();

    public string ConnectionString => _container.GetConnectionString();

    // Testcontainers StartAsync blocks until the container is ready
    // (postgres readiness probe). No sleeps or manual retry loops here.
    // Then explicitly migrate the shared database once: production never
    // auto-migrates, but tests own their schema (Trip W3 pattern).
    public async Task InitializeAsync()
    {
        await _container.StartAsync().ConfigureAwait(false);
        var options = new DbContextOptionsBuilder<MatchingDbContext>()
            .UseNpgsql(ConnectionString)
            .Options;
        await using var db = new MatchingDbContext(options);
        await db.Database.MigrateAsync().ConfigureAwait(false);
    }

    public async Task DisposeAsync() => await _container.DisposeAsync().ConfigureAwait(false);
}

/// <summary>
/// Manual <see cref="TimeProvider"/> for Slice-2 tests: no clock package,
/// no wall-clock dependence. One frozen instant per scenario; advanced
/// explicitly for wall-clock replay proofs.
/// </summary>
public sealed class ManualTimeProvider : TimeProvider
{
    private DateTimeOffset _now;
    private int _utcNowCalls;

    public ManualTimeProvider(DateTimeOffset now)
    {
        _now = now;
    }

    public void Advance(TimeSpan delta) => _now = _now.Add(delta);

    public int UtcNowCalls => Volatile.Read(ref _utcNowCalls);

    public override DateTimeOffset GetUtcNow()
    {
        Interlocked.Increment(ref _utcNowCalls);
        return _now;
    }
}

/// <summary>
/// Deterministic <see cref="ICandidateDiscoverySource"/> stub. Counts calls
/// (replay must not rediscover), serves scripted outcomes per call index,
/// and optionally gates calls on a shared signal so duplicate-create races
/// are orchestrated with a TaskCompletionSource — never Task.Delay/Sleep.
/// </summary>
public sealed class StubDiscoverySource : ICandidateDiscoverySource
{
    private int _calls;
    private readonly Func<int, DiscoveryOutcome> _outcomeForCall;
    private readonly Func<CancellationToken, Task>? _gate;

    public StubDiscoverySource(
        Func<int, DiscoveryOutcome> outcomeForCall,
        Func<CancellationToken, Task>? gate = null)
    {
        _outcomeForCall = outcomeForCall;
        _gate = gate;
    }

    public static StubDiscoverySource Fixed(DiscoveryOutcome outcome) => new(_ => outcome);

    public int CallCount => Volatile.Read(ref _calls);

    public Task<DiscoveryOutcome> DiscoverAsync(
        double latitude,
        double longitude,
        MatchingPolicy policy,
        DateTime evaluatedAtUtc,
        CancellationToken ct = default)
    {
        var call = Interlocked.Increment(ref _calls);
        return InvokeAsync(call, ct);
    }

    private async Task<DiscoveryOutcome> InvokeAsync(int call, CancellationToken ct)
    {
        if (_gate is not null)
            await _gate(ct).ConfigureAwait(false);
        return _outcomeForCall(call);
    }
}

/// <summary>
/// Shared builders for Slice-2 tests: valid raw candidates are fresh at the
/// frozen instant, AVAILABLE, and versioned (version 0 stays valid).
/// </summary>
public static class Slice2Builders
{
    public static readonly DateTimeOffset T0 = new(2026, 10, 8, 12, 0, 0, TimeSpan.Zero);

    public static MatchingPolicy Policy() => MatchingPolicy.Default;

    public static RawCandidate Raw(
        string driverId,
        double distanceMeters,
        int version = 7,
        int ageSeconds = 10,
        DateTime? evaluatedAtUtc = null) => new(
            driverId,
            distanceMeters,
            "AVAILABLE",
            version,
            (evaluatedAtUtc ?? T0.UtcDateTime).AddSeconds(-ageSeconds),
            Capability: null);

    public static DiscoveryOutcome.Discovered Discovered(
        TimeSpan? queryDuration = null,
        params RawCandidate[] candidates) => new(
            candidates,
            CorruptExcluded: 0,
            queryDuration ?? TimeSpan.FromMilliseconds(3));

    public static RankedCandidate Ranked(string driverId, double distanceMeters, int rank, int version = 7) => new(
        new DriverCandidate(driverId, distanceMeters, "AVAILABLE", version, T0.UtcDateTime.AddSeconds(-10), null),
        rank);
}
