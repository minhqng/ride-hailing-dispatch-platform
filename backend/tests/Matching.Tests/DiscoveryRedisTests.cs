using System.Globalization;
using Matching.Domain;
using Matching.Infrastructure;
using StackExchange.Redis;

namespace Matching.Tests;

[Collection("MatchingRedis")]
public sealed class DiscoveryRedisTests
{
    private const string GeoKey = "driver:candidates";
    private static string MetaKey(string driverId) => $"driver:projection:{driverId}";

    private static readonly DateTime T0 = new(2026, 10, 8, 12, 0, 0, DateTimeKind.Utc);

    // Pickup fixture (Ho Chi Minh City synthetic coordinates, test-only).
    private const double PickupLat = 10.7620;
    private const double PickupLon = 106.6820;

    private readonly MatchingRedisFixture _redis;

    public DiscoveryRedisTests(MatchingRedisFixture redis)
    {
        _redis = redis;
    }

    private MatchingPolicy Policy(double radius = 1000, int budget = 20, int scan = 200) => MatchingPolicy.Default with
    {
        RadiusMeters = radius,
        CandidateBudget = budget,
        FreshnessThreshold = TimeSpan.FromSeconds(60),
        MaxDiscoveryScan = scan,
    };

    private async Task SeedAsync(string driverId, double lat, double lon,
        string status = "AVAILABLE", int version = 7, DateTime? capturedAt = null,
        bool writeHash = true, string? versionRaw = null)
    {
        var db = _redis.Db;
        await db.GeoAddAsync(GeoKey, lon, lat, driverId);
        if (!writeHash)
            return;
        await db.HashSetAsync(MetaKey(driverId), new HashEntry[]
        {
            new("derivedStatus", status),
            new("aggregateVersion", versionRaw ?? version.ToString(CultureInfo.InvariantCulture)),
            new("capturedAt", (capturedAt ?? T0.AddSeconds(-10)).ToUniversalTime().ToString("o", CultureInfo.InvariantCulture)),
            new("deviceSessionId", "sess-1"),
            new("sequenceNo", "3"),
            new("lastLocationMessageId", "m-1"),
        });
    }

    private static double MetersNorth(double meters) => PickupLat + meters / 111320.0;

    private async Task<DiscoveryOutcome> SeedThenDiscoverAsync(
        Func<Task> seed, double radius = 1000, int budget = 20, int scan = 200, DateTime? evaluatedAt = null)
    {
        await _redis.FlushAsync();
        await seed();
        var adapter = new CandidateDiscoveryAdapter(_redis.Mux);
        return await adapter.DiscoverAsync(PickupLat, PickupLon, Policy(radius, budget, scan), evaluatedAt ?? T0);
    }

    private static MatchingComputationResult Compute(DiscoveryOutcome.Discovered d, MatchingPolicy policy) =>
        MatchingComputation.Compute(d.Candidates, d.CorruptExcluded, policy, T0);

    [Fact]
    public async Task NearbyAvailable_Discovered()
    {
        var outcome = await SeedThenDiscoverAsync(() => SeedAsync("NEARBY", MetersNorth(100), PickupLon));
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        Assert.Contains(ok.Candidates, c => c.DriverId == "NEARBY");
    }

    [Fact]
    public async Task OutOfRadius_Absent()
    {
        var outcome = await SeedThenDiscoverAsync(() => SeedAsync("OUT-OF-RADIUS", MetersNorth(1500), PickupLon));
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        Assert.DoesNotContain(ok.Candidates, c => c.DriverId == "OUT-OF-RADIUS");
    }

    [Fact]
    public async Task RadiusBoundary_InclusiveInsideExclusiveOutside()
    {
        var outcome = await SeedThenDiscoverAsync(async () =>
        {
            await SeedAsync("BOUNDARY-IN", MetersNorth(990), PickupLon);
            await SeedAsync("BOUNDARY-OUT", MetersNorth(1010), PickupLon);
        });
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        Assert.Contains(ok.Candidates, c => c.DriverId == "BOUNDARY-IN");
        Assert.DoesNotContain(ok.Candidates, c => c.DriverId == "BOUNDARY-OUT");
    }

    [Fact]
    public async Task MultipleCandidates_DeterministicOrderIndependentOfInsertion()
    {
        // Inserted far → near (reverse of rank): canonical order must still be near → far.
        var outcome = await SeedThenDiscoverAsync(async () =>
        {
            await SeedAsync("ORDER-FAR", MetersNorth(900), PickupLon);
            await SeedAsync("ORDER-MID", MetersNorth(500), PickupLon);
            await SeedAsync("ORDER-NEAR", MetersNorth(100), PickupLon);
        });
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        var result = Compute(ok, Policy());
        Assert.Equal(new[] { "ORDER-NEAR", "ORDER-MID", "ORDER-FAR" },
            result.Ranked.Select(r => r.Candidate.DriverId).ToArray());
    }

    [Fact]
    public async Task NonAvailable_StaleProjectionMember_ExcludedByComputation()
    {
        var outcome = await SeedThenDiscoverAsync(() => SeedAsync("RESERVED-DRIVER", MetersNorth(100), PickupLon, status: "RESERVED"));
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        Assert.Contains(ok.Candidates, c => c.DriverId == "RESERVED-DRIVER");
        var result = Compute(ok, Policy());
        Assert.DoesNotContain(result.Ranked, r => r.Candidate.DriverId == "RESERVED-DRIVER");
        Assert.Equal(1, result.Counters.WrongStatusExcluded);
    }

    [Fact]
    public async Task FreshCandidate_Eligible()
    {
        var outcome = await SeedThenDiscoverAsync(
            () => SeedAsync("FRESH", MetersNorth(100), PickupLon, capturedAt: T0.AddSeconds(-10)));
        var result = Compute(Assert.IsType<DiscoveryOutcome.Discovered>(outcome), Policy());
        Assert.Contains(result.Ranked, r => r.Candidate.DriverId == "FRESH");
    }

    [Fact]
    public async Task StaleCandidate_Excluded()
    {
        var outcome = await SeedThenDiscoverAsync(
            () => SeedAsync("STALE", MetersNorth(100), PickupLon, capturedAt: T0.AddMinutes(-10)));
        var result = Compute(Assert.IsType<DiscoveryOutcome.Discovered>(outcome), Policy());
        Assert.DoesNotContain(result.Ranked, r => r.Candidate.DriverId == "STALE");
        Assert.Equal(1, result.Counters.StaleExcluded);
    }

    [Fact]
    public async Task MissingMetadata_DroppedAsCorrupt()
    {
        var outcome = await SeedThenDiscoverAsync(
            () => SeedAsync("NO-METADATA", MetersNorth(100), PickupLon, writeHash: false));
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        Assert.DoesNotContain(ok.Candidates, c => c.DriverId == "NO-METADATA");
        Assert.Equal(1, ok.CorruptExcluded);
    }

    [Fact]
    public async Task InvalidVersion_ExcludedNeverInvented()
    {
        var outcome = await SeedThenDiscoverAsync(
            () => SeedAsync("BAD-VERSION", MetersNorth(100), PickupLon, versionRaw: "not-a-version"));
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        var raw = Assert.Single(ok.Candidates, c => c.DriverId == "BAD-VERSION");
        Assert.Null(raw.ObservedDriverVersion);
        var result = Compute(ok, Policy());
        Assert.DoesNotContain(result.Ranked, r => r.Candidate.DriverId == "BAD-VERSION");
        Assert.Equal(1, result.Counters.InvalidVersionExcluded);
    }

    [Fact]
    public async Task RedisUnavailable_DependencyUnavailableNotEmpty()
    {
        using var dead = ConnectionMultiplexer.Connect("127.0.0.1:1,abortConnect=false,connectTimeout=500,syncTimeout=500");
        var adapter = new CandidateDiscoveryAdapter(dead);
        var outcome = await adapter.DiscoverAsync(PickupLat, PickupLon, Policy(), T0);
        var unavailable = Assert.IsType<DiscoveryOutcome.DependencyUnavailable>(outcome);
        Assert.StartsWith("degraded:", unavailable.Reason);
    }

    [Fact]
    public async Task GeoWrongType_DependencyFailureNotNoDriver()
    {
        await _redis.FlushAsync();
        await _redis.Db.StringSetAsync(GeoKey, "not-a-geo-index");
        var adapter = new CandidateDiscoveryAdapter(_redis.Mux);
        var outcome = await adapter.DiscoverAsync(PickupLat, PickupLon, Policy(), T0);
        var unavailable = Assert.IsType<DiscoveryOutcome.DependencyUnavailable>(outcome);
        Assert.Equal("degraded:projection-wrongtype", unavailable.Reason);
    }

    [Fact]
    public async Task DistanceTie_DriverIdOrdinalTieBreak()
    {
        var outcome = await SeedThenDiscoverAsync(async () =>
        {
            await SeedAsync("TIE-B", MetersNorth(100), PickupLon);
            await SeedAsync("TIE-A", MetersNorth(100), PickupLon);
        });
        var result = Compute(Assert.IsType<DiscoveryOutcome.Discovered>(outcome), Policy());
        Assert.Equal(new[] { "TIE-A", "TIE-B" },
            result.Ranked.Select(r => r.Candidate.DriverId).ToArray());
    }

    [Fact]
    public async Task Budget_TruncatesAfterRanking()
    {
        var outcome = await SeedThenDiscoverAsync(async () =>
        {
            await SeedAsync("BUDGET-C", MetersNorth(300), PickupLon);
            await SeedAsync("BUDGET-A", MetersNorth(100), PickupLon);
            await SeedAsync("BUDGET-B", MetersNorth(200), PickupLon);
        }, budget: 2);
        var result = Compute(Assert.IsType<DiscoveryOutcome.Discovered>(outcome), Policy(budget: 2));
        Assert.Equal(new[] { "BUDGET-A", "BUDGET-B" },
            result.Ranked.Select(r => r.Candidate.DriverId).ToArray());
    }

    [Fact]
    public async Task OtherCulture_SameRanking()
    {
        var outcome = await SeedThenDiscoverAsync(async () =>
        {
            await SeedAsync("CULTURE-B", MetersNorth(500), PickupLon);
            await SeedAsync("CULTURE-A", MetersNorth(100), PickupLon);
        });
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        var previous = CultureInfo.CurrentCulture;
        try
        {
            CultureInfo.CurrentCulture = new CultureInfo("fr-FR");
            var result = Compute(ok, Policy());
            Assert.Equal(new[] { "CULTURE-A", "CULTURE-B" },
                result.Ranked.Select(r => r.Candidate.DriverId).ToArray());
        }
        finally
        {
            CultureInfo.CurrentCulture = previous;
        }
    }

    [Fact]
    public async Task Capability_RequiredButProjectionCarriesNone_ExcludedFailClosed()
    {
        var outcome = await SeedThenDiscoverAsync(() => SeedAsync("CAPABILITY", MetersNorth(100), PickupLon));
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        var strict = Compute(ok, Policy() with { RequiredCapability = "xl" });
        Assert.Empty(strict.Ranked);
        Assert.Equal(1, strict.Counters.CapabilityExcluded);
        var open = Compute(ok, Policy());
        Assert.Contains(open.Ranked, r => r.Candidate.DriverId == "CAPABILITY");
    }

    [Fact]
    public async Task Cancellation_BeforeWork_PropagatesDistinctFromDependencyFailure()
    {
        await _redis.FlushAsync();
        var adapter = new CandidateDiscoveryAdapter(_redis.Mux);
        using var cts = new CancellationTokenSource();
        cts.Cancel();
        await Assert.ThrowsAsync<OperationCanceledException>(() =>
            adapter.DiscoverAsync(PickupLat, PickupLon, Policy(), T0, cts.Token));
    }

    [Fact]
    public async Task DensePopulation_MetadataWorkHardBounded()
    {
        async Task SeedDense()
        {
            for (int i = 0; i < 300; i++)
                await SeedAsync($"DENSE-{i:D3}", MetersNorth(50 + (i % 900)), PickupLon);
        }

        var outcome = await SeedThenDiscoverAsync(SeedDense, budget: 20, scan: 100);
        var truncated = Assert.IsType<DiscoveryOutcome.Incomplete>(outcome);
        Assert.Equal(100, truncated.ScannedMembers);
        Assert.Equal(100, truncated.Candidates.Count + truncated.CorruptExcluded);
    }

    [Fact]
    public async Task StaleNearSaturation_FreshFartherStillDiscovered()
    {
        async Task SeedMixed()
        {
            for (int i = 0; i < 30; i++)
                await SeedAsync($"SATURATED-STALE-{i:D2}", MetersNorth(50 + i * 10), PickupLon,
                    capturedAt: T0.AddMinutes(-10));
            for (int i = 0; i < 3; i++)
                await SeedAsync($"SATURATED-FRESH-{i}", MetersNorth(700 + i * 50), PickupLon);
        }

        var outcome = await SeedThenDiscoverAsync(SeedMixed, budget: 20, scan: 200);
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        var result = Compute(ok, Policy(scan: 200));
        Assert.Equal(3, result.Ranked.Count);
        Assert.All(result.Ranked, r => Assert.StartsWith("SATURATED-FRESH-", r.Candidate.DriverId));
        Assert.Equal(30, result.Counters.StaleExcluded);
    }

    [Fact]
    public async Task ScanLimitReached_IncompleteNeverEmptyComplete()
    {
        async Task SeedMany()
        {
            for (int i = 0; i < 60; i++)
                await SeedAsync($"SCAN-LIMIT-{i:D2}", MetersNorth(50 + (i % 900)), PickupLon);
        }

        var outcome = await SeedThenDiscoverAsync(SeedMany, budget: 5, scan: 10);
        var truncated = Assert.IsType<DiscoveryOutcome.Incomplete>(outcome);
        Assert.Equal(10, truncated.ScannedMembers);
        Assert.Equal(10, truncated.Candidates.Count + truncated.CorruptExcluded);
        Assert.NotEmpty(truncated.Candidates);
    }

    [Fact]
    public async Task RadiusExhausted_CompletePartialAllowed()
    {
        async Task SeedFew()
        {
            for (int i = 0; i < 3; i++)
                await SeedAsync($"EXHAUSTED-{i}", MetersNorth(100 + i * 50), PickupLon);
        }

        var outcome = await SeedThenDiscoverAsync(SeedFew, budget: 20, scan: 100);
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        Assert.Equal(3, ok.Candidates.Count);
        Assert.Equal(0, ok.CorruptExcluded);
    }

    [Fact]
    public async Task BoundedDiscovery_RankingDeterministic()
    {
        async Task SeedSome()
        {
            await SeedAsync("BOUNDED-C", MetersNorth(300), PickupLon);
            await SeedAsync("BOUNDED-A", MetersNorth(100), PickupLon);
            await SeedAsync("BOUNDED-B", MetersNorth(200), PickupLon);
        }

        await _redis.FlushAsync();
        await SeedSome();
        var adapter = new CandidateDiscoveryAdapter(_redis.Mux);
        var first = Compute(Assert.IsType<DiscoveryOutcome.Discovered>(
            await adapter.DiscoverAsync(PickupLat, PickupLon, Policy(), T0)), Policy());
        var second = Compute(Assert.IsType<DiscoveryOutcome.Discovered>(
            await adapter.DiscoverAsync(PickupLat, PickupLon, Policy(), T0)), Policy());
        Assert.Equal(
            first.Ranked.Select(r => r.Candidate.DriverId),
            second.Ranked.Select(r => r.Candidate.DriverId));
        Assert.Equal(new[] { "BOUNDED-A", "BOUNDED-B", "BOUNDED-C" },
            first.Ranked.Select(r => r.Candidate.DriverId).ToArray());
    }

    [Fact]
    public async Task Members_FetchedAtMostOnce()
    {
        async Task SeedSome()
        {
            for (int i = 0; i < 15; i++)
                await SeedAsync($"FETCH-ONCE-{i:D2}", MetersNorth(60 + i * 40), PickupLon);
        }

        var outcome = await SeedThenDiscoverAsync(SeedSome);
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        Assert.Equal(15, ok.Candidates.Count + ok.CorruptExcluded);
        Assert.Equal(15, ok.Candidates.Select(c => c.DriverId).Distinct().Count());
    }

    [Fact]
    public async Task PoisonedMemberMetadata_DroppedAloneHealthySurvive()
    {
        await _redis.FlushAsync();
        await SeedAsync("POISONED-A", MetersNorth(100), PickupLon);
        await SeedAsync("POISONED-B", MetersNorth(120), PickupLon);
        await SeedAsync("POISONED-C", MetersNorth(140), PickupLon);
        await _redis.Db.KeyDeleteAsync(MetaKey("POISONED-B"));
        await _redis.Db.StringSetAsync(MetaKey("POISONED-B"), "not-a-hash");
        var adapter = new CandidateDiscoveryAdapter(_redis.Mux);
        var outcome = await adapter.DiscoverAsync(PickupLat, PickupLon, Policy(), T0);
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        Assert.Contains(ok.Candidates, c => c.DriverId == "POISONED-A");
        Assert.Contains(ok.Candidates, c => c.DriverId == "POISONED-C");
        Assert.DoesNotContain(ok.Candidates, c => c.DriverId == "POISONED-B");
        Assert.Equal(1, ok.CorruptExcluded);
    }

    [Fact]
    public async Task SlowDependency_TimeoutDegradesNeverEscapes()
    {
        await _redis.FlushAsync();
        await SeedAsync("SLOW", MetersNorth(100), PickupLon);
        try
        {
            // 7500ms exceeds StackExchange.Redis's default 5000ms timeout
            // while staying bounded for a real integration suite.
            await _redis.Db.ExecuteAsync("CLIENT", "PAUSE", "7500", "ALL");
            var adapter = new CandidateDiscoveryAdapter(_redis.Mux);
            var outcome = await adapter.DiscoverAsync(PickupLat, PickupLon, Policy(), T0);
            var unavailable = Assert.IsType<DiscoveryOutcome.DependencyUnavailable>(outcome);
            Assert.StartsWith("degraded:", unavailable.Reason);
        }
        finally
        {
            try { await _redis.Db.ExecuteAsync("CLIENT", "UNPAUSE"); }
            catch (Exception)
            {
                // Best-effort cleanup; the pause expires on its own after 2000ms.
            }
        }
    }
}
