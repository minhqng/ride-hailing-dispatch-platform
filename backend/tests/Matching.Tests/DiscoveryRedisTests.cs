using System.Globalization;
using Matching.Domain;
using Matching.Infrastructure;
using StackExchange.Redis;

namespace Matching.Tests;

// Real-Redis discovery proof (B-W05-01/02): R1–R14. Fixtures are written in
// the exact W4 projection shape (driver:candidates GEO + driver:projection:{id}
// hash) via direct Redis writes — no Driver assembly reference by design.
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
    public async Task R1_NearbyAvailable_Discovered()
    {
        var outcome = await SeedThenDiscoverAsync(() => SeedAsync("W5-R1", MetersNorth(100), PickupLon));
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        Assert.Contains(ok.Candidates, c => c.DriverId == "W5-R1");
    }

    [Fact]
    public async Task R2_OutOfRadius_Absent()
    {
        var outcome = await SeedThenDiscoverAsync(() => SeedAsync("W5-R2", MetersNorth(1500), PickupLon));
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        Assert.DoesNotContain(ok.Candidates, c => c.DriverId == "W5-R2");
    }

    [Fact]
    public async Task R3_RadiusBoundary_InclusiveInsideExclusiveOutside()
    {
        var outcome = await SeedThenDiscoverAsync(async () =>
        {
            await SeedAsync("W5-R3-IN", MetersNorth(990), PickupLon);
            await SeedAsync("W5-R3-OUT", MetersNorth(1010), PickupLon);
        });
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        Assert.Contains(ok.Candidates, c => c.DriverId == "W5-R3-IN");
        Assert.DoesNotContain(ok.Candidates, c => c.DriverId == "W5-R3-OUT");
    }

    [Fact]
    public async Task R4_MultipleCandidates_DeterministicOrderIndependentOfInsertion()
    {
        // Inserted far → near (reverse of rank): canonical order must still be near → far.
        var outcome = await SeedThenDiscoverAsync(async () =>
        {
            await SeedAsync("W5-R4-FAR", MetersNorth(900), PickupLon);
            await SeedAsync("W5-R4-MID", MetersNorth(500), PickupLon);
            await SeedAsync("W5-R4-NEAR", MetersNorth(100), PickupLon);
        });
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        var result = Compute(ok, Policy());
        Assert.Equal(new[] { "W5-R4-NEAR", "W5-R4-MID", "W5-R4-FAR" },
            result.Ranked.Select(r => r.Candidate.DriverId).ToArray());
    }

    [Fact]
    public async Task R5_NonAvailable_StaleProjectionMember_ExcludedByComputation()
    {
        // A RESERVED member still GEO-indexed (stale projection view): discovery is
        // advisory and returns it raw; eligibility excludes it. Authority stays with Driver.
        var outcome = await SeedThenDiscoverAsync(() => SeedAsync("W5-R5", MetersNorth(100), PickupLon, status: "RESERVED"));
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        Assert.Contains(ok.Candidates, c => c.DriverId == "W5-R5");
        var result = Compute(ok, Policy());
        Assert.DoesNotContain(result.Ranked, r => r.Candidate.DriverId == "W5-R5");
        Assert.Equal(1, result.Counters.WrongStatusExcluded);
    }

    [Fact]
    public async Task R6_FreshCandidate_Eligible()
    {
        var outcome = await SeedThenDiscoverAsync(
            () => SeedAsync("W5-R6", MetersNorth(100), PickupLon, capturedAt: T0.AddSeconds(-10)));
        var result = Compute(Assert.IsType<DiscoveryOutcome.Discovered>(outcome), Policy());
        Assert.Contains(result.Ranked, r => r.Candidate.DriverId == "W5-R6");
    }

    [Fact]
    public async Task R7_StaleCandidate_Excluded()
    {
        var outcome = await SeedThenDiscoverAsync(
            () => SeedAsync("W5-R7", MetersNorth(100), PickupLon, capturedAt: T0.AddMinutes(-10)));
        var result = Compute(Assert.IsType<DiscoveryOutcome.Discovered>(outcome), Policy());
        Assert.DoesNotContain(result.Ranked, r => r.Candidate.DriverId == "W5-R7");
        Assert.Equal(1, result.Counters.StaleExcluded);
    }

    [Fact]
    public async Task R8_MissingMetadata_DroppedAsCorrupt()
    {
        var outcome = await SeedThenDiscoverAsync(
            () => SeedAsync("W5-R8", MetersNorth(100), PickupLon, writeHash: false));
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        Assert.DoesNotContain(ok.Candidates, c => c.DriverId == "W5-R8");
        Assert.Equal(1, ok.CorruptExcluded);
    }

    [Fact]
    public async Task R9_InvalidVersion_ExcludedNeverInvented()
    {
        var outcome = await SeedThenDiscoverAsync(
            () => SeedAsync("W5-R9", MetersNorth(100), PickupLon, versionRaw: "not-a-version"));
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        var raw = Assert.Single(ok.Candidates, c => c.DriverId == "W5-R9");
        Assert.Null(raw.ObservedDriverVersion);
        var result = Compute(ok, Policy());
        Assert.DoesNotContain(result.Ranked, r => r.Candidate.DriverId == "W5-R9");
        Assert.Equal(1, result.Counters.InvalidVersionExcluded);
    }

    [Fact]
    public async Task R10_RedisUnavailable_DependencyUnavailableNotEmpty()
    {
        using var dead = ConnectionMultiplexer.Connect("127.0.0.1:1,abortConnect=false,connectTimeout=500,syncTimeout=500");
        var adapter = new CandidateDiscoveryAdapter(dead);
        var outcome = await adapter.DiscoverAsync(PickupLat, PickupLon, Policy(), T0);
        var unavailable = Assert.IsType<DiscoveryOutcome.DependencyUnavailable>(outcome);
        Assert.StartsWith("degraded:", unavailable.Reason);
    }

    [Fact]
    public async Task R11_GeoWrongType_DependencyFailureNotNoDriver()
    {
        await _redis.FlushAsync();
        await _redis.Db.StringSetAsync(GeoKey, "not-a-geo-index");
        var adapter = new CandidateDiscoveryAdapter(_redis.Mux);
        var outcome = await adapter.DiscoverAsync(PickupLat, PickupLon, Policy(), T0);
        var unavailable = Assert.IsType<DiscoveryOutcome.DependencyUnavailable>(outcome);
        Assert.Equal("degraded:projection-wrongtype", unavailable.Reason);
    }

    [Fact]
    public async Task R12_DistanceTie_DriverIdOrdinalTieBreak()
    {
        var outcome = await SeedThenDiscoverAsync(async () =>
        {
            await SeedAsync("W5-R12-B", MetersNorth(100), PickupLon);
            await SeedAsync("W5-R12-A", MetersNorth(100), PickupLon);
        });
        var result = Compute(Assert.IsType<DiscoveryOutcome.Discovered>(outcome), Policy());
        Assert.Equal(new[] { "W5-R12-A", "W5-R12-B" },
            result.Ranked.Select(r => r.Candidate.DriverId).ToArray());
    }

    [Fact]
    public async Task R13_Budget_TruncatesAfterRanking()
    {
        var outcome = await SeedThenDiscoverAsync(async () =>
        {
            await SeedAsync("W5-R13-C", MetersNorth(300), PickupLon);
            await SeedAsync("W5-R13-A", MetersNorth(100), PickupLon);
            await SeedAsync("W5-R13-B", MetersNorth(200), PickupLon);
        }, budget: 2);
        var result = Compute(Assert.IsType<DiscoveryOutcome.Discovered>(outcome), Policy(budget: 2));
        Assert.Equal(new[] { "W5-R13-A", "W5-R13-B" },
            result.Ranked.Select(r => r.Candidate.DriverId).ToArray());
    }

    [Fact]
    public async Task R14_OtherCulture_SameRanking()
    {
        var outcome = await SeedThenDiscoverAsync(async () =>
        {
            await SeedAsync("W5-R14-B", MetersNorth(500), PickupLon);
            await SeedAsync("W5-R14-A", MetersNorth(100), PickupLon);
        });
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        var previous = CultureInfo.CurrentCulture;
        try
        {
            CultureInfo.CurrentCulture = new CultureInfo("fr-FR");
            var result = Compute(ok, Policy());
            Assert.Equal(new[] { "W5-R14-A", "W5-R14-B" },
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
        // W4 projection has no capability field: a required-capability policy
        // excludes (fail-closed); the default policy (no constraint) passes.
        var outcome = await SeedThenDiscoverAsync(() => SeedAsync("W5-CAP", MetersNorth(100), PickupLon));
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        var strict = Compute(ok, Policy() with { RequiredCapability = "xl" });
        Assert.Empty(strict.Ranked);
        Assert.Equal(1, strict.Counters.CapabilityExcluded);
        var open = Compute(ok, Policy());
        Assert.Contains(open.Ranked, r => r.Candidate.DriverId == "W5-CAP");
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
    public async Task B1_DensePopulation_MetadataWorkHardBounded()
    {
        // F1: 300 valid drivers in radius with scan cap 100 → at most 100 GEO rows
        // materialize and at most 100 metadata reads, reported truthfully as
        // Incomplete (radius not exhausted). Never 300 tasks.
        async Task SeedDense()
        {
            for (int i = 0; i < 300; i++)
                await SeedAsync($"W5-B1-{i:D3}", MetersNorth(50 + (i % 900)), PickupLon);
        }

        var outcome = await SeedThenDiscoverAsync(SeedDense, budget: 20, scan: 100);
        var truncated = Assert.IsType<DiscoveryOutcome.Incomplete>(outcome);
        Assert.Equal(100, truncated.ScannedMembers);
        Assert.Equal(100, truncated.Candidates.Count + truncated.CorruptExcluded);
    }

    [Fact]
    public async Task B2_StaleNearSaturation_FreshFartherStillDiscovered()
    {
        // F1/§15: 30 stale-near drivers must not hide 3 fresh-farther drivers inside
        // the scan bound. A naive COUNT-budget cap would return complete-empty here.
        async Task SeedMixed()
        {
            for (int i = 0; i < 30; i++)
                await SeedAsync($"W5-B2-STALE-{i:D2}", MetersNorth(50 + i * 10), PickupLon,
                    capturedAt: T0.AddMinutes(-10));
            for (int i = 0; i < 3; i++)
                await SeedAsync($"W5-B2-FRESH-{i}", MetersNorth(700 + i * 50), PickupLon);
        }

        var outcome = await SeedThenDiscoverAsync(SeedMixed, budget: 20, scan: 200);
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        var result = Compute(ok, Policy(scan: 200));
        Assert.Equal(3, result.Ranked.Count);
        Assert.All(result.Ranked, r => Assert.StartsWith("W5-B2-FRESH-", r.Candidate.DriverId));
        Assert.Equal(30, result.Counters.StaleExcluded);
    }

    [Fact]
    public async Task B3_ScanLimitReached_IncompleteNeverEmptyComplete()
    {
        // F1/§13: 60 valid drivers with scan cap 10 (budget 5) → the bound hides
        // possible members, so the outcome must be Incomplete: partial candidates,
        // never a complete empty/partial result and never NO_DRIVER.
        async Task SeedMany()
        {
            for (int i = 0; i < 60; i++)
                await SeedAsync($"W5-B3-{i:D2}", MetersNorth(50 + (i % 900)), PickupLon);
        }

        var outcome = await SeedThenDiscoverAsync(SeedMany, budget: 5, scan: 10);
        var truncated = Assert.IsType<DiscoveryOutcome.Incomplete>(outcome);
        Assert.Equal(10, truncated.ScannedMembers);
        Assert.Equal(10, truncated.Candidates.Count + truncated.CorruptExcluded);
        Assert.NotEmpty(truncated.Candidates);
    }

    [Fact]
    public async Task B4_RadiusExhausted_CompletePartialAllowed()
    {
        // Fewer members than the scan cap → genuinely complete; partial/empty is
        // truthful here (contrast B3, where the cap hides possible members).
        async Task SeedFew()
        {
            for (int i = 0; i < 3; i++)
                await SeedAsync($"W5-B4-{i}", MetersNorth(100 + i * 50), PickupLon);
        }

        var outcome = await SeedThenDiscoverAsync(SeedFew, budget: 20, scan: 100);
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        Assert.Equal(3, ok.Candidates.Count);
        Assert.Equal(0, ok.CorruptExcluded);
    }

    [Fact]
    public async Task B5_BoundedDiscovery_RankingDeterministic()
    {
        async Task SeedSome()
        {
            await SeedAsync("W5-B5-C", MetersNorth(300), PickupLon);
            await SeedAsync("W5-B5-A", MetersNorth(100), PickupLon);
            await SeedAsync("W5-B5-B", MetersNorth(200), PickupLon);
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
        Assert.Equal(new[] { "W5-B5-A", "W5-B5-B", "W5-B5-C" },
            first.Ranked.Select(r => r.Candidate.DriverId).ToArray());
    }

    [Fact]
    public async Task B6_Members_FetchedAtMostOnce()
    {
        // Single bounded pass: every GEO row yields at most one metadata read, so
        // candidates + corrupt equals GEO rows with no duplicate driver identities.
        async Task SeedSome()
        {
            for (int i = 0; i < 15; i++)
                await SeedAsync($"W5-B6-{i:D2}", MetersNorth(60 + i * 40), PickupLon);
        }

        var outcome = await SeedThenDiscoverAsync(SeedSome);
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        Assert.Equal(15, ok.Candidates.Count + ok.CorruptExcluded);
        Assert.Equal(15, ok.Candidates.Select(c => c.DriverId).Distinct().Count());
    }

    [Fact]
    public async Task P1_PoisonedMemberMetadata_DroppedAloneHealthySurvive()
    {
        // F3: one member metadata key with the wrong Redis type must drop only
        // that member (corruptExcluded), never fail the whole radius.
        await _redis.FlushAsync();
        await SeedAsync("W5-P1-A", MetersNorth(100), PickupLon);
        await SeedAsync("W5-P1-B", MetersNorth(120), PickupLon);
        await SeedAsync("W5-P1-C", MetersNorth(140), PickupLon);
        await _redis.Db.KeyDeleteAsync(MetaKey("W5-P1-B"));
        await _redis.Db.StringSetAsync(MetaKey("W5-P1-B"), "not-a-hash");
        var adapter = new CandidateDiscoveryAdapter(_redis.Mux);
        var outcome = await adapter.DiscoverAsync(PickupLat, PickupLon, Policy(), T0);
        var ok = Assert.IsType<DiscoveryOutcome.Discovered>(outcome);
        Assert.Contains(ok.Candidates, c => c.DriverId == "W5-P1-A");
        Assert.Contains(ok.Candidates, c => c.DriverId == "W5-P1-C");
        Assert.DoesNotContain(ok.Candidates, c => c.DriverId == "W5-P1-B");
        Assert.Equal(1, ok.CorruptExcluded);
    }

    [Fact]
    public async Task T_SlowDependency_TimeoutDegradesNeverEscapes()
    {
        // F2: a genuinely slow dependency (server pauses past the client timeout)
        // must surface as DependencyUnavailable — never an escaped exception,
        // never candidates, never NO_DRIVER. CLIENT PAUSE stalls all connections
        // deterministically (pause 2000ms >> client 300ms); UNPAUSE in finally so
        // later tests never observe the stall. NOTE: on the pinned client this
        // stall surfaces as connection loss; the redis-timeout arm itself is
        // pinned deterministically by PinnedClientTimeoutInstance (real
        // RedisTimeoutException through the real classifier, no timing).
        await _redis.FlushAsync();
        await SeedAsync("W5-T", MetersNorth(100), PickupLon);
        var endpoint = _redis.Mux.GetEndPoints()[0].ToString();
        var options = ConfigurationOptions.Parse($"{endpoint},allowAdmin=true,abortConnect=false,syncTimeout=300,asyncTimeout=300,connectTimeout=2000");
        using var slow = await ConnectionMultiplexer.ConnectAsync(options);
        try
        {
            // Warm the discovery connection so CLIENT PAUSE stalls commands, not handshake.
            await slow.GetDatabase().PingAsync();
            await _redis.Db.ExecuteAsync("CLIENT", "PAUSE", "2000", "ALL");
            var adapter = new CandidateDiscoveryAdapter(slow);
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
