extern alias DriverSvc;
extern alias MatchingSvc;

// F-13 single cross-service Redis proof: Driver HTTP → real projection →
// Matching discovery, same Redis, same identity/session, no seeded candidate.
using System.Net;
using System.Net.Http.Json;
using DriverSvc::Driver.Infrastructure;
using MatchingSvc::Matching.Domain;
using MatchingSvc::Matching.Infrastructure;

namespace DriverMatching.Integration;

public sealed class DriverToMatchingSharedRedisTests : IAsyncLifetime
{
    private readonly SharedRedisHost _redis = new();
    private readonly SharedPostgresHost _postgres = new();

    public async Task InitializeAsync()
    {
        await _postgres.InitializeAsync();
        await _redis.InitializeAsync();
    }

    public async Task DisposeAsync()
    {
        await _redis.DisposeAsync();
        await _postgres.DisposeAsync();
    }

    private static double MetersNorth(double meters) => 10.7620 + meters / 111320.0;
    private const double PickupLon = 106.6820;
    private const double PickupLat = 10.7620;

    private HttpClient DriverClient(string driverId, out SharedDriverApiFactory factory)
    {
        factory = new SharedDriverApiFactory(_redis.Mux, _postgres.ConnectionString);
        var client = factory.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", driverId);
        client.DefaultRequestHeaders.Add("X-Test-Role", "Driver");
        return client;
    }

    private static MatchingPolicy Policy() => MatchingPolicy.Default with
    {
        RadiusMeters = 1000,
        CandidateBudget = 20,
        FreshnessThreshold = TimeSpan.FromMinutes(10),
        MaxDiscoveryScan = 200,
    };

    [Fact]
    public async Task DriverOnline_Location_MatchingAppears_Offline_MatchingGone_StaleRejected()
    {
        await _redis.FlushAsync();
        var driverId = $"W5-X-{Guid.NewGuid():N}";
        await _postgres.SeedOfflineAsync(driverId);
        using var client = DriverClient(driverId, out var factory);
        using (factory)
        {
            // Driver HTTP GoOnline (actual projection write, session sess-x).
            var online = await client.PostAsJsonAsync("/driver/go-online", new
            {
                deviceSessionId = "sess-x",
                sequenceNo = 1L,
                messageId = "m-x-1",
                lat = MetersNorth(100),
                lon = PickupLon,
                capturedAt = DateTime.UtcNow,
                accuracyMeters = (double?)5,
            });
            Assert.Equal(HttpStatusCode.OK, online.StatusCode);

            // Driver HTTP location upload (same session, newer sequence).
            var fixTime = DateTime.UtcNow;
            var location = await client.PostAsJsonAsync("/driver/location", new
            {
                deviceSessionId = "sess-x",
                sequenceNo = 2L,
                messageId = "m-x-2",
                lat = MetersNorth(120),
                lon = PickupLon,
                capturedAt = fixTime,
                accuracyMeters = (double?)5,
            });
            Assert.Equal(HttpStatusCode.OK, location.StatusCode);

            // Observable GEO via shared Redis (no manual seeding).
            var geo = await _redis.Db.GeoPositionAsync(_redis.GeoKey, driverId);
            Assert.NotNull(geo);

            // Actual production Matching discovery adapter against the SAME Redis.
            var adapter = new CandidateDiscoveryAdapter(_redis.Mux);
            var found = await adapter.DiscoverAsync(PickupLat, PickupLon, Policy(), DateTime.UtcNow);
            var discovered = Assert.IsType<DiscoveryOutcome.Discovered>(found);
            Assert.Contains(discovered.Candidates, c => c.DriverId == driverId);

            // Driver HTTP GoOffline (same session, next sequence).
            var offline = await client.PostAsJsonAsync("/driver/go-offline", new
            {
                deviceSessionId = "sess-x",
                sequenceNo = 3L,
                messageId = "m-x-3",
            });
            Assert.Equal(HttpStatusCode.OK, offline.StatusCode);

            var geoAfter = await _redis.Db.GeoPositionAsync(_redis.GeoKey, driverId);
            Assert.Null(geoAfter);

            var gone = await adapter.DiscoverAsync(PickupLat, PickupLon, Policy(), DateTime.UtcNow);
            var goneDiscovered = Assert.IsType<DiscoveryOutcome.Discovered>(gone);
            Assert.DoesNotContain(goneDiscovered.Candidates, c => c.DriverId == driverId);

            // Stale upload after offline is truthfully rejected (409), never APPLIED.
            var stale = await client.PostAsJsonAsync("/driver/location", new
            {
                deviceSessionId = "sess-x",
                sequenceNo = 4L,
                messageId = "m-x-4",
                lat = MetersNorth(100),
                lon = PickupLon,
                capturedAt = DateTime.UtcNow,
                accuracyMeters = (double?)5,
            });
            Assert.Equal(HttpStatusCode.Conflict, stale.StatusCode);

            var geoStale = await _redis.Db.GeoPositionAsync(_redis.GeoKey, driverId);
            Assert.Null(geoStale);
            var stillGone = await adapter.DiscoverAsync(PickupLat, PickupLon, Policy(), DateTime.UtcNow);
            var stillGoneDiscovered = Assert.IsType<DiscoveryOutcome.Discovered>(stillGone);
            Assert.DoesNotContain(stillGoneDiscovered.Candidates, c => c.DriverId == driverId);
        }
    }
}
