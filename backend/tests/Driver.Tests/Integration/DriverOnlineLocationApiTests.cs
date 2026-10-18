using System.Net;
using System.Net.Http.Json;
using Driver.Infrastructure;
using Driver.Tests.Integration;

namespace Driver.Tests.Integration;

// W05 vertical-slice proof (D-W05-01/02/05/06): real Driver HTTP seam over a
// real-Redis derived projection, discovered through the real Matching
// candidate path shape (GEO + projection hash). Each test uses a unique
// driver identity; FLUSHALL isolation per test.
[Collection(DriverPostgresCollection.Name)]
public sealed class DriverOnlineLocationApiTests : IAsyncLifetime
{
    private readonly DriverPostgresFixture _pg;
    private readonly RedisTestHost _redis;

    public DriverOnlineLocationApiTests(DriverPostgresFixture pg)
    {
        _pg = pg;
        _redis = new RedisTestHost();
    }

    public Task InitializeAsync() => _redis.InitializeAsync();

    public Task DisposeAsync() => _redis.DisposeAsync();

    private static double MetersNorth(double meters) => 10.7620 + meters / 111320.0;

    private HttpClient CreateDriverClient(string driverId, out DriverApiFactory factory)
    {
        factory = new DriverApiFactory(_redis.Mux, _pg.ConnectionString);
        var client = factory.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", driverId);
        client.DefaultRequestHeaders.Add("X-Test-Role", "Driver");
        return client;
    }

    private static object GoOnlineBody(string session, long seq, string message, double lat, double lon) => new
    {
        deviceSessionId = session,
        sequenceNo = seq,
        messageId = message,
        lat,
        lon,
        capturedAt = DateTime.UtcNow,
        accuracyMeters = (double?)5,
    };

    [Fact]
    public async Task GoOnline_Then_State_Then_Location_Then_Offline()
    {
        await _redis.FlushAsync();
        var driverId = $"W5-DRV-{Guid.NewGuid():N}";
        await DriverSeed.SeedOfflineAsync(_pg.PgOptions(), driverId, 0);
        using var client = CreateDriverClient(driverId, out var factory);
        using (factory)
        {
            // Existing authoritative row reads as OFFLINE before GoOnline.
            var offlineState = await client.GetAsync("/driver/state");
            Assert.Equal(HttpStatusCode.OK, offlineState.StatusCode);

            // GoOnline with a fresh fix records AVAILABLE v1.
            var online = await client.PostAsJsonAsync("/driver/go-online",
                GoOnlineBody("sess-1", 1, "m-1", MetersNorth(100), 106.6820));
            Assert.Equal(HttpStatusCode.OK, online.StatusCode);
            var onlineDoc = await online.Content.ReadFromJsonAsync<System.Text.Json.JsonElement>();
            Assert.Equal("AVAILABLE", onlineDoc.GetProperty("status").GetString());
            Assert.Equal(1, onlineDoc.GetProperty("version").GetInt32());

            // Canonical readback reflects the transition.
            var state = await client.GetAsync("/driver/state");
            Assert.Equal(HttpStatusCode.OK, state.StatusCode);
            var stateDoc = await state.Content.ReadFromJsonAsync<System.Text.Json.JsonElement>();
            Assert.Equal(driverId, stateDoc.GetProperty("driverId").GetString());
            Assert.Equal("AVAILABLE", stateDoc.GetProperty("status").GetString());

            // Projection is discoverable through the B-owned namespace.
            var geo = await _redis.Db.GeoPositionAsync(
                RedisProjectionFunction.CandidatesGeoKey, driverId);
            Assert.NotNull(geo);

            // Location upload with a newer sequence applies.
            var fixTime = DateTime.UtcNow;
            var location = await client.PostAsJsonAsync("/driver/location", new
            {
                deviceSessionId = "sess-1",
                sequenceNo = 2L,
                messageId = "m-2",
                lat = MetersNorth(120),
                lon = 106.6820,
                capturedAt = fixTime,
                accuracyMeters = (double?)5,
            });
            Assert.Equal(HttpStatusCode.OK, location.StatusCode);
            var locationDoc = await location.Content.ReadFromJsonAsync<System.Text.Json.JsonElement>();
            Assert.Equal("APPLIED", locationDoc.GetProperty("code").GetString());

            // Exact replay of the same sample is honestly reported as stale, never an error.
            var duplicate = await client.PostAsJsonAsync("/driver/location", new
            {
                deviceSessionId = "sess-1",
                sequenceNo = 2L,
                messageId = "m-2",
                lat = MetersNorth(120),
                lon = 106.6820,
                capturedAt = fixTime,
                accuracyMeters = (double?)5,
            });
            Assert.Equal(HttpStatusCode.OK, duplicate.StatusCode);
            var duplicateDoc = await duplicate.Content.ReadFromJsonAsync<System.Text.Json.JsonElement>();
            Assert.Equal("IGNORED_AS_STALE", duplicateDoc.GetProperty("code").GetString());

            // GoOffline removes GEO membership; the driver is ineligible.
            var offline = await client.PostAsJsonAsync("/driver/go-offline", new
            {
                deviceSessionId = "sess-1",
                sequenceNo = 3L,
                messageId = "m-3",
            });
            Assert.Equal(HttpStatusCode.OK, offline.StatusCode);
            var offlineDoc = await offline.Content.ReadFromJsonAsync<System.Text.Json.JsonElement>();
            Assert.Equal("OFFLINE", offlineDoc.GetProperty("status").GetString());

            var geoAfter = await _redis.Db.GeoPositionAsync(
                RedisProjectionFunction.CandidatesGeoKey, driverId);
            Assert.Null(geoAfter);

            // Stale location can no longer re-add an AVAILABLE driver.
            var staleUpload = await client.PostAsJsonAsync("/driver/location", new
            {
                deviceSessionId = "sess-1",
                sequenceNo = 4L,
                messageId = "m-4",
                lat = MetersNorth(100),
                lon = 106.6820,
                capturedAt = DateTime.UtcNow,
                accuracyMeters = (double?)5,
            });
            Assert.Equal(HttpStatusCode.Conflict, staleUpload.StatusCode);
        }
    }

    [Fact]
    public async Task Unauthenticated_Write_Is401_And_WrongRole_Is403()
    {
        await _redis.FlushAsync();
        using var factory = new DriverApiFactory(_redis.Mux);
        using var anonymous = factory.CreateClient();
        var denied = await anonymous.PostAsJsonAsync("/driver/go-online",
            GoOnlineBody("sess-1", 1, "m-1", MetersNorth(100), 106.6820));
        Assert.Equal(HttpStatusCode.Unauthorized, denied.StatusCode);

        using var rider = factory.CreateClient();
        rider.DefaultRequestHeaders.Add("X-Test-Sub", "someone");
        rider.DefaultRequestHeaders.Add("X-Test-Role", "Rider");
        var forbidden = await rider.PostAsJsonAsync("/driver/go-online",
            GoOnlineBody("sess-1", 1, "m-1", MetersNorth(100), 106.6820));
        Assert.Equal(HttpStatusCode.Forbidden, forbidden.StatusCode);
    }

    [Fact]
    public async Task GoOnline_With_StaleFix_Is409_And_InvalidCoordinates_Are400()
    {
        await _redis.FlushAsync();
        var driverId = $"W5-DRV-{Guid.NewGuid():N}";
        await DriverSeed.SeedOfflineAsync(_pg.PgOptions(), driverId, 0);
        using var client = CreateDriverClient(driverId, out var factory);
        using (factory)
        {
            var stale = await client.PostAsJsonAsync("/driver/go-online", new
            {
                deviceSessionId = "sess-1",
                sequenceNo = 1L,
                messageId = "m-1",
                lat = MetersNorth(100),
                lon = 106.6820,
                capturedAt = DateTime.UtcNow.AddHours(-1),
                accuracyMeters = (double?)5,
            });
            Assert.Equal(HttpStatusCode.Conflict, stale.StatusCode);

            var invalid = await client.PostAsJsonAsync("/driver/go-online", new
            {
                deviceSessionId = "sess-1",
                sequenceNo = 1L,
                messageId = "m-1",
                lat = 999.0,
                lon = 106.6820,
                capturedAt = DateTime.UtcNow,
                accuracyMeters = (double?)5,
            });
            Assert.Equal(HttpStatusCode.BadRequest, invalid.StatusCode);
        }
    }

    [Fact]
    public async Task Second_GoOnline_Without_Offline_Is409()
    {
        await _redis.FlushAsync();
        var driverId = $"W5-DRV-{Guid.NewGuid():N}";
        await DriverSeed.SeedOfflineAsync(_pg.PgOptions(), driverId, 0);
        using var client = CreateDriverClient(driverId, out var factory);
        using (factory)
        {
            var first = await client.PostAsJsonAsync("/driver/go-online",
                GoOnlineBody("sess-1", 1, "m-1", MetersNorth(100), 106.6820));
            Assert.Equal(HttpStatusCode.OK, first.StatusCode);

            var second = await client.PostAsJsonAsync("/driver/go-online",
                GoOnlineBody("sess-1", 2, "m-2", MetersNorth(110), 106.6820));
            Assert.Equal(HttpStatusCode.Conflict, second.StatusCode);
        }
    }
}
