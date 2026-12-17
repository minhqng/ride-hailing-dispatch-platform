using Matching.Domain;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Testcontainers.PostgreSql;

namespace Matching.Tests;

[CollectionDefinition(Name)]
public sealed class MatchingPostgresCollection : ICollectionFixture<MatchingPostgresFixture>
{
    public const string Name = "matching-postgres";
}

public sealed class MatchingPostgresFixture : IAsyncLifetime
{
    private readonly PostgreSqlContainer _container = new PostgreSqlBuilder("postgres:18.6")
        .WithDatabase("matching_db")
        .WithUsername("matching_app")
        .WithPassword("matching-test-only")
        .Build();

    public string ConnectionString => _container.GetConnectionString();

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

public static class MatchingTestBuilders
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
