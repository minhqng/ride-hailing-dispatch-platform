using System.Net;
using System.Net.Http.Json;
using Driver.Application;
using Driver.Infrastructure.Persistence;
using Driver.Tests.Integration;

namespace Driver.Tests.Integration;

/// <summary>
/// Authoritative HTTP proofs: production Driver endpoints, real PostgreSQL
/// and real Redis run together. PostgreSQL rows are the final oracle.
/// </summary>
[Collection(DriverPostgresCollection.Name)]
public sealed class DriverAuthoritativeLifecycleApiTests : IAsyncLifetime
{
    private readonly DriverPostgresFixture _pg;
    private readonly RedisTestHost _redis = new();

    public DriverAuthoritativeLifecycleApiTests(DriverPostgresFixture pg) => _pg = pg;

    public Task InitializeAsync() => _redis.InitializeAsync();

    public Task DisposeAsync() => _redis.DisposeAsync();

    private HttpClient DriverClient(
        string driverId,
        out DriverApiFactory factory,
        string? driverConnectionString = null)
    {
        factory = new DriverApiFactory(_redis.Mux, driverConnectionString ?? _pg.ConnectionString);
        var client = factory.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", driverId);
        client.DefaultRequestHeaders.Add("X-Test-Role", "Driver");
        return client;
    }

    private static object Online(string session, long sequence, string message) => new
    {
        deviceSessionId = session,
        sequenceNo = sequence,
        messageId = message,
        lat = 10.762622,
        lon = 106.660172,
        capturedAt = DateTime.UtcNow,
        accuracyMeters = (double?)5,
    };

    private static object Offline(string session, long sequence, string message) => new
    {
        deviceSessionId = session,
        sequenceNo = sequence,
        messageId = message,
    };

    [Fact]
    public async Task HttpResponseLossAfterDurableCommit_IsTransportUncertaintyAndExactRetryDoesNotTransitionAgain()
    {
        await _redis.FlushAsync();
        var id = $"api-response-loss-{Guid.NewGuid():N}";
        const string session = "response-loss-s1";
        const long sequence = 8;
        const string message = "response-loss-offline-8";
        await DriverSeed.SeedAvailableAsync(_pg.PgOptions(), id, 7);

        using var factory = new DriverApiFactory(_redis.Mux, _pg.ConnectionString);
        using (var lossyClient = factory.CreateDefaultClient(new DiscardCompletedResponseHandler()))
        {
            lossyClient.DefaultRequestHeaders.Add("X-Test-Sub", id);
            lossyClient.DefaultRequestHeaders.Add("X-Test-Role", "Driver");

            // The handler throws only after its inner TestServer handler has
            // completed the authenticated production endpoint response. It is
            // deliberately test-only transport loss, not a database fault.
            await Assert.ThrowsAsync<HttpRequestException>(() =>
                lossyClient.PostAsJsonAsync("/driver/go-offline", Offline(session, sequence, message)));
        }

        // A fresh DbContext opens a new PostgreSQL connection. It proves the
        // transaction committed before the HTTP response was discarded.
        var committed = await DriverSeed.LoadAsync(_pg.PgOptions(), id);
        Assert.NotNull(committed);
        Assert.Equal(DriverRowStatuses.Offline, committed.Status);
        Assert.Equal(8, committed.Version);
        Assert.Equal(session, committed.LifecycleSessionId);
        Assert.Equal(sequence, committed.LifecycleSequenceNo);
        Assert.Equal(message, committed.LifecycleMessageId);

        // A contradictory Redis projection cannot become lifecycle authority.
        await _redis.Db.HashSetAsync(_redis.MetaKey(id), new StackExchange.Redis.HashEntry[]
        {
            new("derivedStatus", "AVAILABLE"),
            new("aggregateVersion", "999"),
            new("projectionAuthority", "postgres-v1"),
        });

        using var retryClient = factory.CreateClient();
        retryClient.DefaultRequestHeaders.Add("X-Test-Sub", id);
        retryClient.DefaultRequestHeaders.Add("X-Test-Role", "Driver");

        var authoritativeRead = await retryClient.GetFromJsonAsync<System.Text.Json.JsonElement>("/driver/state");
        Assert.Equal("OFFLINE", authoritativeRead.GetProperty("status").GetString());
        Assert.Equal(8, authoritativeRead.GetProperty("version").GetInt32());

        var replay = await retryClient.PostAsJsonAsync("/driver/go-offline", Offline(session, sequence, message));
        Assert.Equal(HttpStatusCode.OK, replay.StatusCode);
        var replayBody = await replay.Content.ReadFromJsonAsync<System.Text.Json.JsonElement>();
        Assert.Equal("OFFLINE", replayBody.GetProperty("status").GetString());
        Assert.Equal(8, replayBody.GetProperty("version").GetInt32());

        var afterReplay = await DriverSeed.LoadAsync(_pg.PgOptions(), id);
        Assert.NotNull(afterReplay);
        Assert.Equal(DriverRowStatuses.Offline, afterReplay.Status);
        Assert.Equal(8, afterReplay.Version);
    }

    private sealed class DiscardCompletedResponseHandler : DelegatingHandler
    {
        protected override async Task<HttpResponseMessage> SendAsync(
            HttpRequestMessage request,
            CancellationToken cancellationToken)
        {
            using var completedResponse = await base.SendAsync(request, cancellationToken);
            throw new HttpRequestException(
                "Test-only transport loss: the completed HTTP response was discarded before the caller received it.");
        }
    }

    [Fact]
    public async Task ExistingOfflineRow_GoOnlineHttp_CommitsPostgresAndProjectsFreshLocation()
    {
        await _redis.FlushAsync();
        var id = $"api-online-{Guid.NewGuid():N}";
        await DriverSeed.SeedOfflineAsync(_pg.PgOptions(), id, 0);
        using var client = DriverClient(id, out var factory);
        using (factory)
        {
            var response = await client.PostAsJsonAsync("/driver/go-online", Online("s1", 1, "online-1"));
            Assert.Equal(HttpStatusCode.OK, response.StatusCode);
            var body = await response.Content.ReadFromJsonAsync<System.Text.Json.JsonElement>();
            Assert.Equal("AVAILABLE", body.GetProperty("status").GetString());
            Assert.Equal(1, body.GetProperty("version").GetInt32());
            Assert.Equal("applied", response.Headers.GetValues("X-Driver-Projection").Single());
        }

        var row = await DriverSeed.LoadAsync(_pg.PgOptions(), id);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Available, row.Status);
        Assert.Equal(1, row.Version);
        Assert.Equal("s1", row.LifecycleSessionId);
        Assert.NotNull(await _redis.Db.GeoPositionAsync(_redis.GeoKey, id));
    }

    [Fact]
    public async Task MissingRow_GoOnlineFailsClosedWithoutInsertion()
    {
        await _redis.FlushAsync();
        var id = $"api-missing-{Guid.NewGuid():N}";
        using var client = DriverClient(id, out var factory);
        using (factory)
        {
            var response = await client.PostAsJsonAsync("/driver/go-online", Online("s1", 1, "online-1"));
            Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
            var body = await response.Content.ReadFromJsonAsync<System.Text.Json.JsonElement>();
            Assert.Equal("DRIVER_UNKNOWN", body.GetProperty("code").GetString());
        }

        Assert.Null(await DriverSeed.LoadAsync(_pg.PgOptions(), id));
    }

    [Fact]
    public async Task GoOfflineHttp_Replay_CommitsOnceAndReturnsCompatibleStateContract()
    {
        await _redis.FlushAsync();
        var id = $"api-offline-{Guid.NewGuid():N}";
        await DriverSeed.SeedOfflineAsync(_pg.PgOptions(), id, 0);
        using var client = DriverClient(id, out var factory);
        using (factory)
        {
            Assert.Equal(HttpStatusCode.OK, (await client.PostAsJsonAsync("/driver/go-online", Online("s1", 1, "online-1"))).StatusCode);
            var first = await client.PostAsJsonAsync("/driver/go-offline", Offline("s1", 2, "offline-2"));
            Assert.Equal(HttpStatusCode.OK, first.StatusCode);
            var firstBody = await first.Content.ReadFromJsonAsync<System.Text.Json.JsonElement>();
            Assert.Equal("OFFLINE", firstBody.GetProperty("status").GetString());
            Assert.True(firstBody.TryGetProperty("driverId", out _));
            Assert.True(firstBody.TryGetProperty("version", out _));
            Assert.True(firstBody.TryGetProperty("currentTripId", out _));
            Assert.True(firstBody.TryGetProperty("currentReservationId", out _));

            var replay = await client.PostAsJsonAsync("/driver/go-offline", Offline("s1", 2, "offline-2"));
            Assert.Equal(HttpStatusCode.OK, replay.StatusCode);
        }

        var row = await DriverSeed.LoadAsync(_pg.PgOptions(), id);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Offline, row.Status);
        Assert.Equal(2, row.Version);
        Assert.Null(await _redis.Db.GeoPositionAsync(_redis.GeoKey, id));
    }

    [Fact]
    public async Task LegacyAvailableWithoutFence_GoOfflineBootstrapsFenceExactlyOnce()
    {
        await _redis.FlushAsync();
        var id = $"api-legacy-offline-{Guid.NewGuid():N}";
        // This is the physical W6 row shape after the nullable W7 migration:
        // AVAILABLE with the entire lifecycle tuple absent.
        await DriverSeed.SeedAvailableAsync(_pg.PgOptions(), id, 7);
        using var client = DriverClient(id, out var factory);
        using (factory)
        {
            Assert.Equal(HttpStatusCode.OK,
                (await client.PostAsJsonAsync("/driver/go-offline", Offline("legacy-s1", 0, "legacy-offline-0"))).StatusCode);
            Assert.Equal(HttpStatusCode.OK,
                (await client.PostAsJsonAsync("/driver/go-offline", Offline("legacy-s1", 0, "legacy-offline-0"))).StatusCode);
        }

        var row = await DriverSeed.LoadAsync(_pg.PgOptions(), id);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Offline, row.Status);
        Assert.Equal(8, row.Version);
        Assert.Equal("legacy-s1", row.LifecycleSessionId);
        Assert.Equal(0, row.LifecycleSequenceNo);
        Assert.Equal("legacy-offline-0", row.LifecycleMessageId);
        Assert.Equal("GO_OFFLINE", row.LifecycleCommand);
        Assert.NotNull(row.LifecycleCapturedAt);
    }

    [Fact]
    public async Task DelayedDifferentSessionGoOnline_CannotResurrectOfflineOrRestoreRedisMembership()
    {
        await _redis.FlushAsync();
        var id = $"api-no-resurrection-{Guid.NewGuid():N}";
        await DriverSeed.SeedOfflineAsync(_pg.PgOptions(), id, 0);
        using var client = DriverClient(id, out var factory);
        using (factory)
        {
            Assert.Equal(HttpStatusCode.OK,
                (await client.PostAsJsonAsync("/driver/go-online", Online("s1", 1, "s1-online"))).StatusCode);
            Assert.Equal(HttpStatusCode.OK,
                (await client.PostAsJsonAsync("/driver/go-offline", Offline("s1", 2, "s1-offline"))).StatusCode);

            // An arbitrarily future-but-allowed timestamp is not a session rebind credential.
            var delayed = new
            {
                deviceSessionId = "s0",
                sequenceNo = 999L,
                messageId = "delayed-s0-online",
                lat = 10.762622,
                lon = 106.660172,
                capturedAt = DateTime.UtcNow.AddSeconds(30),
                accuracyMeters = (double?)5,
            };
            Assert.Equal(HttpStatusCode.Conflict,
                (await client.PostAsJsonAsync("/driver/go-online", delayed)).StatusCode);
        }

        var row = await DriverSeed.LoadAsync(_pg.PgOptions(), id);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Offline, row.Status);
        Assert.Equal(2, row.Version);
        Assert.Equal("s1", row.LifecycleSessionId);
        Assert.Null(await _redis.Db.GeoPositionAsync(_redis.GeoKey, id));
    }

    [Fact]
    public async Task DuplicateGoOnline_UsesDurableCommandIdentityWithoutSecondTransition()
    {
        await _redis.FlushAsync();
        var id = $"api-replay-{Guid.NewGuid():N}";
        await DriverSeed.SeedOfflineAsync(_pg.PgOptions(), id, 4);
        using var client = DriverClient(id, out var factory);
        using (factory)
        {
            Assert.Equal(HttpStatusCode.OK, (await client.PostAsJsonAsync("/driver/go-online", Online("s1", 5, "online-5"))).StatusCode);
            Assert.Equal(HttpStatusCode.OK, (await client.PostAsJsonAsync("/driver/go-online", Online("s1", 5, "online-5"))).StatusCode);
        }

        var row = await DriverSeed.LoadAsync(_pg.PgOptions(), id);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Available, row.Status);
        Assert.Equal(5, row.Version);
    }

    [Theory]
    [InlineData(DriverRowStatuses.Reserved)]
    [InlineData(DriverRowStatuses.OnTrip)]
    public async Task ReservedAndOnTrip_CannotGoOffline(string status)
    {
        await _redis.FlushAsync();
        var id = $"api-blocked-{Guid.NewGuid():N}";
        var reservation = Guid.NewGuid();
        var trip = Guid.NewGuid();
        if (status == DriverRowStatuses.Reserved)
        {
            await DriverSeed.SeedReservedAsync(_pg.PgOptions(), id, 7, reservation, trip);
        }
        else
        {
            await DriverSeed.SeedAsync(_pg.PgOptions(), DriverRecord.Create(
                id, status, 7, reservation, trip, DriverBuilders.T0.UtcDateTime));
        }

        using var client = DriverClient(id, out var factory);
        using (factory)
        {
            var response = await client.PostAsJsonAsync("/driver/go-offline", Offline("s1", 9, "offline-9"));
            Assert.Equal(HttpStatusCode.Conflict, response.StatusCode);
        }

        var row = await DriverSeed.LoadAsync(_pg.PgOptions(), id);
        Assert.NotNull(row);
        Assert.Equal(status, row.Status);
        Assert.Equal(7, row.Version);
        Assert.Equal(reservation, row.ReservationId);
    }

    [Fact]
    public async Task RedisFailureAfterPostgresCommit_ReturnsAuthoritativeSuccessWithDegradedHeader()
    {
        var id = $"api-redis-down-{Guid.NewGuid():N}";
        await DriverSeed.SeedOfflineAsync(_pg.PgOptions(), id, 0);
        using var dead = await StackExchange.Redis.ConnectionMultiplexer.ConnectAsync(
            "127.0.0.1:1,abortConnect=false,connectTimeout=200,asyncTimeout=200");
        using var factory = new DriverApiFactory(dead, _pg.ConnectionString);
        using var client = factory.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", id);
        client.DefaultRequestHeaders.Add("X-Test-Role", "Driver");

        var response = await client.PostAsJsonAsync("/driver/go-online", Online("s1", 1, "online-1"));

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal("degraded", response.Headers.GetValues("X-Driver-Projection").Single());
        var row = await DriverSeed.LoadAsync(_pg.PgOptions(), id);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Available, row.Status);
        Assert.Equal(1, row.Version);
    }

    [Fact]
    public async Task HttpGoOfflineWins_ReserveConflictsWithoutHistory()
    {
        // The committed HTTP transition is the authority boundary. Reserve
        // then observes OFFLINE through its own production transaction; it
        // cannot create a reservation or history record. The separate real
        // concurrent-race test covers unscheduled simultaneous arrivals.
        await _redis.FlushAsync();
        var id = $"api-http-offline-wins-{Guid.NewGuid():N}";
        await DriverSeed.SeedOfflineAsync(_pg.PgOptions(), id, 0);
        var reservation = Guid.NewGuid();
        var trip = Guid.NewGuid();

        using var client = DriverClient(id, out var factory);
        using (factory)
        {
            Assert.Equal(HttpStatusCode.OK,
                (await client.PostAsJsonAsync("/driver/go-online", Online("s1", 1, "online-1"))).StatusCode);
            var offline = await client.PostAsJsonAsync("/driver/go-offline", Offline("s1", 2, "offline-2"));
            var reserve = await DriverBuilders.Service(_pg.PgOptions()).ReserveAsync(
                DriverBuilders.Reserve(id, trip, reservation, 2));
            Assert.Equal(HttpStatusCode.OK, offline.StatusCode);
            var notAvailable = Assert.IsType<ReserveDriverOutcome.DefinitivelyRejected>(reserve);
            Assert.Equal("not-available:OFFLINE", notAvailable.Reason);
        }

        var row = await DriverSeed.LoadAsync(_pg.PgOptions(), id);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Offline, row.Status);
        Assert.Equal(2, row.Version);
        Assert.Null(await DriverSeed.LoadHistoryAsync(_pg.PgOptions(), reservation));
    }

    [Fact]
    public async Task ReserveWins_HttpGoOfflineConflictsWithoutDetaching()
    {
        await _redis.FlushAsync();
        var id = $"api-reserve-wins-{Guid.NewGuid():N}";
        await DriverSeed.SeedOfflineAsync(_pg.PgOptions(), id, 0);
        var reservation = Guid.NewGuid();
        var trip = Guid.NewGuid();

        using var client = DriverClient(id, out var factory);
        using (factory)
        {
            Assert.Equal(HttpStatusCode.OK,
                (await client.PostAsJsonAsync("/driver/go-online", Online("s1", 1, "online-1"))).StatusCode);
            var reserve = await DriverBuilders.Service(_pg.PgOptions()).ReserveAsync(
                DriverBuilders.Reserve(id, trip, reservation, 1));
            Assert.IsType<ReserveDriverOutcome.Reserved>(reserve);
            var offline = await client.PostAsJsonAsync("/driver/go-offline", Offline("s1", 2, "offline-2"));
            Assert.Equal(HttpStatusCode.Conflict, offline.StatusCode);
        }

        var row = await DriverSeed.LoadAsync(_pg.PgOptions(), id);
        Assert.NotNull(row);
        Assert.Equal(DriverRowStatuses.Reserved, row.Status);
        Assert.Equal(2, row.Version);
        Assert.Equal(reservation, row.ReservationId);
        Assert.NotNull(await DriverSeed.LoadHistoryAsync(_pg.PgOptions(), reservation));
    }

}
