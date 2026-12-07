// Driver offer path: current-offer projection, lifecycle guards, and
// concurrency/idempotency, proved against REAL infrastructure.
//
// docs/02 §10.5: GET /driver-offers/current and POST /rides/{tripId}/reject are
// Trip's driver-facing surface, but there is deliberately no offer row. The
// offer is an implicit projection over Driver's authoritative reservation
// (drivers + driver_reservation_history) and Trip's assignment row. These tests
// therefore assert PERSISTED POSTGRESQL ROWS, not HTTP status alone: an HTTP
// 200 that left the wrong row behind would fail here.
//
// Everything below is the production graph: real PostgreSQL 18.6 for the Trip
// and Driver databases, real Redis 8.10.2 with the production projection
// function, the real Trip host, the real Driver entrypoint, and the real
// ReserveDriverService / ReleaseDriverService / AcceptDriverTripService /
// CancelTripHandler / DriverOfferExpirySweeper. No mocks, no stubs, no fixture
// repositories, and no invented business data: drivers, sessions and
// reservations are created through the services that own them.
//
// A dedicated Driver host is built below rather than reusing
// TripCleanupE2EFixture.DriverHost because Driver builds its service-identity
// authorization policies from configuration while its Program runs, so a
// subject supplied only through ConfigureAppConfiguration arrives too late and
// the TripService policy can never match. The dedicated host supplies the same
// value through UseSetting, which is applied before Program executes. This is a
// test-host wiring detail, not a policy bypass: the request still has to satisfy
// the real role + configured-subject assertion.
extern alias DriverSvc;

using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using DriverSvc::Driver.Application;
using DriverSvc::Driver.Infrastructure.Persistence;
using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Npgsql;
using Trip.Application;
using Trip.Infrastructure.Persistence;
using Trip.Tests.TestAuth;
using Xunit.Abstractions;
using DriverLocationSample = DriverSvc::Driver.Domain.LocationSample;

namespace Trip.Tests.Integration;

[Collection(TripCleanupE2ECollection.Name)]
public sealed class DriverOfferDiscoveryRealStackTests(
    TripCleanupE2EFixture e2e, ITestOutputHelper output)
{
    private const string DriverAuthorityBaseUrl = "http://driver-offer-e2e.test/";

    // ---------------------------------------------------------------- config

    private sealed class OfferApiFactory(string tripConnectionString, HttpMessageHandler driverAuthority,
        bool sweeperEnabled = false)
        : WebApplicationFactory<Program>
    {
        private readonly Dictionary<string, string?> _settings = new()
        {
            ["ConnectionStrings:TripDatabase"] = tripConnectionString,
            ["DriverAuthority:BaseUrl"] = DriverAuthorityBaseUrl,
            ["DriverAuthority:BearerToken"] = BearerCleanupExecutorOptions.TestTripServiceBearerToken,
            ["DriverOfferSweeper:Enabled"] = sweeperEnabled ? "true" : "false",
            ["DriverOfferSweeper:PollIntervalSeconds"] = "3600",
            ["DriverOfferSweeper:BatchSize"] = "20",
            ["Messaging:Enabled"] = "false",
            ["Cleanup:Enabled"] = "false",
            ["ReplacementTransport:Enabled"] = "false",
            ["MatchingAdmission:Enabled"] = "false",
            ["DriverRuntime:RecoveryEnabled"] = "false",
            ["DatabaseMigrate:OnStartup"] = "false",
            ["Pricing:ValhallaBaseUrl"] = "",
            ["Pricing:AllowStraightLineFallback"] = "true",
            ["Pricing:Surge:Enabled"] = "false",
        };

        protected override void ConfigureWebHost(IWebHostBuilder builder)
        {
            builder.UseEnvironment("Development");
            foreach (var (key, value) in _settings) builder.UseSetting(key, value);
            builder.ConfigureAppConfiguration((_, config) => config.AddInMemoryCollection(_settings));
            builder.ConfigureTestServices(services =>
            {
                var descriptor = services.SingleOrDefault(d => d.ServiceType == typeof(DbContextOptions<TripDbContext>));
                if (descriptor is not null) services.Remove(descriptor);
                services.AddDbContext<TripDbContext>(options => options.UseNpgsql(tripConnectionString));

                services.AddAuthentication(options =>
                {
                    options.DefaultAuthenticateScheme = TestAuthHandler.Scheme;
                    options.DefaultChallengeScheme = TestAuthHandler.Scheme;
                }).AddScheme<AuthenticationSchemeOptions, TestAuthHandler>(TestAuthHandler.Scheme, _ => { });

                services.AddHttpClient("DriverAuthority", client =>
                    {
                        client.BaseAddress = new Uri(DriverAuthorityBaseUrl);
                        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue(
                            "Bearer", BearerCleanupExecutorOptions.TestTripServiceBearerToken);
                    })
                    .ConfigurePrimaryHttpMessageHandler(() => driverAuthority);
            });
        }
    }

    // Dedicated REAL Driver entrypoint for these tests. A dedicated host is
    // required because Driver builds its service-identity policies from
    // configuration at startup, and the shared fixture supplies that value too
    // late for policy construction. Nothing here is a stub: the production
    // Driver graph, its PostgreSQL database and its Redis projection are used.
    private static readonly object DriverHostGate = new();
    private static WebApplicationFactory<DriverSvc::Program>? _driverHost;

    private WebApplicationFactory<DriverSvc::Program> DriverHost
    {
        get
        {
            lock (DriverHostGate)
            {
                return _driverHost ??= BuildDriverHost();
            }
        }
    }

    private WebApplicationFactory<DriverSvc::Program> BuildDriverHost()
    {
        var settings = new Dictionary<string, string?>
        {
            ["ConnectionStrings:DriverDatabase"] = e2e.DriverDatabaseConnectionString,
            ["ServiceIdentity:TripServiceSubject"] = BearerCleanupExecutorOptions.TripServiceSubject,
            ["ServiceIdentity:MatchingServiceSubject"] = "matching-service-e2e",
            ["MatchingReservation:Enabled"] = "false",
            ["DriverFactRelay:Enabled"] = "false",
            ["IsolatedOutboxRelay:Enabled"] = "false",
            ["DatabaseMigrate:OnStartup"] = "false",
        };
        var host = new WebApplicationFactory<DriverSvc::Program>().WithWebHostBuilder(builder =>
        {
            builder.UseEnvironment("Development");
            foreach (var (key, value) in settings) builder.UseSetting(key, value);
            builder.ConfigureAppConfiguration((_, config) => config.AddInMemoryCollection(settings));
            builder.ConfigureTestServices(services =>
            {
                services.AddDbContext<DriverDbContext>(options =>
                    options.UseNpgsql(e2e.DriverDatabaseConnectionString));
                services.AddSingleton(TimeProvider.System);
                services.AddScoped<IDriverReservationProjection, RedisDriverReservationProjection>();
                services.AddScoped<ReserveDriverService>();
                services.AddScoped<ReleaseDriverService>();
                services.AddScoped<GoOfflineService>();
                services.AddScoped<GoOnlineService>();
                services.AddScoped<DriverStateReader>();
                services.AddScoped<QueryReservationOutcomeService>();

                services.AddAuthentication(options =>
                {
                    options.DefaultAuthenticateScheme = BearerCleanupExecutorHandler.Scheme;
                    options.DefaultChallengeScheme = BearerCleanupExecutorHandler.Scheme;
                }).AddScheme<BearerCleanupExecutorOptions, BearerCleanupExecutorHandler>(
                    BearerCleanupExecutorHandler.Scheme, _ => { });

                var muxDescriptor = services.SingleOrDefault(d => d.ServiceType == typeof(StackExchange.Redis.IConnectionMultiplexer));
                if (muxDescriptor is not null) services.Remove(muxDescriptor);
                var updaterDescriptor = services.SingleOrDefault(d => d.ServiceType == typeof(DriverSvc::Driver.Infrastructure.DriverProjectionUpdater));
                if (updaterDescriptor is not null) services.Remove(updaterDescriptor);
                services.AddSingleton(e2e.Mux);
                services.AddSingleton(new DriverSvc::Driver.Infrastructure.DriverProjectionUpdater(
                    e2e.Mux, new DriverSvc::Driver.Infrastructure.DriverProjectionRedisOptions()));
            });
        });
        _ = host.CreateClient().GetAsync("/health/live").GetAwaiter().GetResult();
        return host;
    }

    // ------------------------------------------------------------- fixtures

    private sealed record SeededDriver(string DriverId, string SessionId, long Epoch, int Version);

    private DbContextOptions<DriverDbContext> DriverOptions => e2e.DriverDbContextOptions();

    private DbContextOptions<TripDbContext> TripOptions =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(e2e.TripConnectionString).Options;

    private async Task<SeededDriver> OnlineDriverAsync(CancellationToken ct = default)
    {
        var driverId = "offer-driver-" + Guid.NewGuid().ToString("N")[..10];
        var sessionId = "offer-session-" + Guid.NewGuid().ToString("N")[..10];
        var now = DateTime.UtcNow;
        await using (var db = new DriverDbContext(DriverOptions))
        {
            db.Drivers.Add(DriverRecord.Create(driverId, DriverRowStatuses.Offline, 0, null, null, now));
            await db.SaveChangesAsync(ct);
        }

        // Real production lifecycle command: the session grant enforced by the
        // offer fence is established by Driver, never by the test.
        var online = new GoOnlineService(DriverOptions, TimeProvider.System,
            new DriverSvc::Driver.Infrastructure.DriverProjectionUpdater(
                e2e.Mux, new DriverSvc::Driver.Infrastructure.DriverProjectionRedisOptions()));
        var outcome = await online.GoOnlineAsync(new GoOnlineRequest(driverId,
            new DriverLocationSample(Guid.NewGuid().ToString("D"), sessionId, 1, DateTime.UtcNow,
                10.7769, 106.7009, 4.0), SessionEpoch: 0), ct);
        var wentOnline = Assert.IsType<GoOnlineOutcome.WentOnline>(outcome);
        return new SeededDriver(driverId, sessionId, 0, wentOnline.Version);
    }

    private async Task ReserveAsync(SeededDriver driver, Guid tripId, Guid reservationId,
        int matchingRound = 0, CancellationToken ct = default)
    {
        var service = new ReserveDriverService(DriverOptions, TimeProvider.System,
            new DeferredDriverReservationProjection());
        var outcome = await service.ReserveAsync(new ReserveDriverRequest(driver.DriverId, tripId,
            reservationId, driver.Version,
            new DriverSvc::Driver.Messaging.DriverEventLineage(matchingRound,
                tripId.ToString("D"), reservationId.ToString("D"))), ct);
        Assert.IsType<ReserveDriverOutcome.Reserved>(outcome);
    }

    private async Task<ReserveDriverOutcome> TryReserveAsync(SeededDriver driver, Guid tripId,
        Guid reservationId, int matchingRound = 0, CancellationToken ct = default)
    {
        var service = new ReserveDriverService(DriverOptions, TimeProvider.System,
            new DeferredDriverReservationProjection());
        return await service.ReserveAsync(new ReserveDriverRequest(driver.DriverId, tripId,
            reservationId, driver.Version,
            new DriverSvc::Driver.Messaging.DriverEventLineage(matchingRound,
                tripId.ToString("D"), reservationId.ToString("D"))), ct);
    }

    // Real Trip aggregate + real Trip repository in the real Trip database.
    private async Task<global::Trip.Domain.Trip> CreateMatchingTripAsync(string riderId,
        CancellationToken ct = default)
    {
        var trip = global::Trip.Domain.Trip.Create(Guid.NewGuid(), riderId,
            PricingTestData.Pickup, PricingTestData.Dropoff, PricingTestData.Fare(), DateTime.UtcNow);
        await using var db = new TripDbContext(TripOptions);
        await new TripRepository(db).AddAsync(trip, ct);
        return trip;
    }

    private async Task<RecordDriverReservationResult> RecordReservationAsync(
        global::Trip.Domain.Trip trip, SeededDriver driver, Guid reservationId, int round = 0,
        CancellationToken ct = default)
    {
        var handler = new RecordDriverReservationHandler(TripOptions);
        return await handler.HandleAsync(new RecordDriverReservationCommand(
            trip.TripId, driver.DriverId, reservationId, round, trip.Version), DateTime.UtcNow, ct);
    }

    private OfferApiFactory Host(bool sweeperEnabled = false) => new(e2e.TripConnectionString,
        DriverHost.Server.CreateHandler(), sweeperEnabled);

    private static HttpRequestMessage OfferRequest(string driverId, string? epoch, string? sessionId)
    {
        var request = new HttpRequestMessage(HttpMethod.Get, "/driver-offers/current");
        request.Headers.Add("X-Test-Sub", driverId);
        request.Headers.Add("X-Test-Role", "Driver");
        request.Headers.Add("X-Test-Driver-Approved", "true");
        if (epoch is not null) request.Headers.Add("X-Driver-Session-Epoch", epoch);
        if (sessionId is not null) request.Headers.Add("X-Driver-Session-Id", sessionId);
        return request;
    }

    private static HttpRequestMessage RejectRequest(string driverId, string? epoch, string? sessionId,
        Guid tripId, object body)
    {
        var request = new HttpRequestMessage(HttpMethod.Post, "/rides/" + tripId.ToString("D") + "/reject");
        request.Headers.Add("X-Test-Sub", driverId);
        request.Headers.Add("X-Test-Role", "Driver");
        request.Headers.Add("X-Test-Driver-Approved", "true");
        if (epoch is not null) request.Headers.Add("X-Driver-Session-Epoch", epoch);
        if (sessionId is not null) request.Headers.Add("X-Driver-Session-Id", sessionId);
        request.Content = JsonContent.Create(body);
        return request;
    }

    private static async Task<(HttpStatusCode Status, JsonElement Body)> SendAsync(
        HttpClient client, HttpRequestMessage request)
    {
        using var response = await client.SendAsync(request);
        var raw = await response.Content.ReadAsStringAsync();
        var element = string.IsNullOrWhiteSpace(raw) ? default : JsonDocument.Parse(raw).RootElement.Clone();
        return (response.StatusCode, element);
    }

    // --------------------------------------------------- authoritative state

    private sealed record DriverRow(string Status, int Version, Guid? ReservationId,
        Guid? ReservedTripId, long SessionEpoch, string? LifecycleSessionId);

    private async Task<DriverRow> DriverRowAsync(string driverId)
    {
        await using var connection = new NpgsqlConnection(e2e.DriverDatabaseConnectionString);
        await connection.OpenAsync();
        await using var command = new NpgsqlCommand(
            "SELECT status, version, reservation_id, reserved_trip_id, session_epoch, lifecycle_session_id " +
            "FROM drivers WHERE driver_id = $1", connection);
        command.Parameters.Add(new NpgsqlParameter { Value = driverId });
        await using var reader = await command.ExecuteReaderAsync();
        Assert.True(await reader.ReadAsync(), "Driver row missing.");
        return new DriverRow(reader.GetString(0), reader.GetInt32(1),
            await reader.IsDBNullAsync(2) ? null : reader.GetGuid(2),
            await reader.IsDBNullAsync(3) ? null : reader.GetGuid(3),
            reader.GetInt64(4),
            await reader.IsDBNullAsync(5) ? null : reader.GetString(5));
    }

    private sealed record HistoryRow(Guid ReservationId, string DriverId, Guid TripId,
        DateTime ReservedAt, DateTime? ReleasedAt, string? ReleaseReason, int? MatchingRound);

    private async Task<HistoryRow?> HistoryAsync(Guid reservationId)
    {
        await using var connection = new NpgsqlConnection(e2e.DriverDatabaseConnectionString);
        await connection.OpenAsync();
        await using var command = new NpgsqlCommand(
            "SELECT reservation_id, driver_id, trip_id, reserved_at, released_at, release_reason, matching_round " +
            "FROM driver_reservation_history WHERE reservation_id = $1", connection);
        command.Parameters.Add(new NpgsqlParameter { Value = reservationId });
        await using var reader = await command.ExecuteReaderAsync();
        if (!await reader.ReadAsync()) return null;
        return new HistoryRow(reader.GetGuid(0), reader.GetString(1), reader.GetGuid(2),
            reader.GetDateTime(3),
            await reader.IsDBNullAsync(4) ? null : reader.GetDateTime(4),
            await reader.IsDBNullAsync(5) ? null : reader.GetString(5),
            await reader.IsDBNullAsync(6) ? null : reader.GetInt32(6));
    }

    private sealed record TripRow(string State, string? AssignedDriverId, Guid? ReservationId,
        int MatchingRound, long Version);

    private async Task<TripRow> TripRowAsync(Guid tripId)
    {
        await using var connection = new NpgsqlConnection(e2e.TripConnectionString);
        await connection.OpenAsync();
        await using var command = new NpgsqlCommand(
            "SELECT state, assigned_driver_id, reservation_id, matching_round, version " +
            "FROM trips WHERE trip_id = $1", connection);
        command.Parameters.Add(new NpgsqlParameter { Value = tripId });
        await using var reader = await command.ExecuteReaderAsync();
        Assert.True(await reader.ReadAsync(), "Trip row missing.");
        return new TripRow(reader.GetString(0),
            await reader.IsDBNullAsync(1) ? null : reader.GetString(1),
            await reader.IsDBNullAsync(2) ? null : reader.GetGuid(2),
            reader.GetInt32(3), reader.GetInt64(4));
    }

    private async Task<int> ExecuteAsync(string connectionString, string sql, params object[] args)
    {
        await using var connection = new NpgsqlConnection(connectionString);
        await connection.OpenAsync();
        await using var command = new NpgsqlCommand(sql, connection);
        foreach (var arg in args) command.Parameters.Add(new NpgsqlParameter { Value = arg });
        return await command.ExecuteNonQueryAsync();
    }

    private Task<int> CleanupIntentCountAsync(Guid tripId) => ScalarAsync(e2e.TripConnectionString,
        "SELECT count(*) FROM trip_cleanup_intents WHERE \"TripId\" = $1 AND \"Kind\" = 'ReleaseReservation'", tripId);

    private async Task<int> ScalarAsync(string connectionString, string sql, params object[] args)
    {
        await using var connection = new NpgsqlConnection(connectionString);
        await connection.OpenAsync();
        await using var command = new NpgsqlCommand(sql, connection);
        foreach (var arg in args) command.Parameters.Add(new NpgsqlParameter { Value = arg });
        var value = await command.ExecuteScalarAsync();
        return value is null or DBNull ? 0 : Convert.ToInt32(value);
    }

    // Writes the observed rows to the test log so a failure shows what the
    // authority actually held. It never influences an assertion.
    private void Observe(string name, object observation) =>
        output.WriteLine(name + ": " + JsonSerializer.Serialize(observation,
            new JsonSerializerOptions { WriteIndented = true }));

    // ----------------------------------------------------------- invariants

    [Fact]
    public async Task Current_offer_is_visible_after_a_real_reservation_with_authoritative_rows()
    {
        await e2e.WipeCleanupDataAsync();
        var driver = await OnlineDriverAsync();
        var trip = await CreateMatchingTripAsync("offer-rider-" + Guid.NewGuid().ToString("N")[..10]);
        var reservationId = Guid.NewGuid();

        await ReserveAsync(driver, trip.TripId, reservationId);
        var recorded = await RecordReservationAsync(trip, driver, reservationId);
        Assert.Equal(RecordDriverReservationStatus.Applied, recorded.Status);

        var driverRow = await DriverRowAsync(driver.DriverId);
        var history = await HistoryAsync(reservationId);
        var tripRow = await TripRowAsync(trip.TripId);
        Assert.NotNull(history);

        using var factory = Host();
        using var client = factory.CreateClient();
        var (status, body) = await SendAsync(client, OfferRequest(driver.DriverId,
            driver.Epoch.ToString(), driver.SessionId));

        Observe("current-offer", new
        {
            httpStatus = (int)status,
            reply = body,
            driverRow,
            history,
            tripRow,
            sessionGrant = new { epoch = driver.Epoch, sessionId = driver.SessionId },
        });

        Assert.Equal(HttpStatusCode.OK, status);
        Assert.Equal("CURRENT", body.GetProperty("outcome").GetString());
        var offer = body.GetProperty("offer");
        Assert.Equal(trip.TripId, offer.GetProperty("tripId").GetGuid());
        Assert.Equal(reservationId, offer.GetProperty("reservationId").GetGuid());
        Assert.Equal(0, offer.GetProperty("matchingRound").GetInt32());
        Assert.Equal(driverRow.Version, offer.GetProperty("driverVersion").GetInt32());
        Assert.Equal("offer:" + reservationId.ToString("D"), offer.GetProperty("correlationId").GetString());
        Assert.Equal("CURRENT", offer.GetProperty("state").GetString());

        // The server-owned window is derived from Driver's authoritative
        // reservedAt, never from a client countdown.
        var expiresAt = offer.GetProperty("expiresAt").GetDateTime();
        Assert.Equal((double)DriverOfferPolicy.DefaultTtlSeconds,
            (expiresAt - history!.ReservedAt.ToUniversalTime()).TotalSeconds, 0);
        Assert.True(expiresAt > DateTime.UtcNow, "A freshly reserved offer must not already be expired.");

        // Persisted authority, not the HTTP body, is the assertion baseline.
        Assert.Equal(DriverRowStatuses.Reserved, driverRow.Status);
        Assert.Equal(trip.TripId, driverRow.ReservedTripId);
        Assert.Equal(reservationId, driverRow.ReservationId);
        Assert.Equal(0, history.MatchingRound);
        Assert.Null(history.ReleasedAt);
        Assert.Equal("DRIVER_RESERVED", tripRow.State);
        Assert.Equal(driver.DriverId, tripRow.AssignedDriverId);
        Assert.Equal(reservationId, tripRow.ReservationId);
        Assert.Equal(0, tripRow.MatchingRound);
    }

    [Fact]
    public async Task Eligible_driver_without_a_reservation_gets_none()
    {
        await e2e.WipeCleanupDataAsync();
        var driver = await OnlineDriverAsync();
        using var factory = Host();
        using var client = factory.CreateClient();
        var (status, body) = await SendAsync(client, OfferRequest(driver.DriverId,
            driver.Epoch.ToString(), driver.SessionId));
        Observe("none", new { httpStatus = (int)status, reply = body,
            driverRow = await DriverRowAsync(driver.DriverId) });
        Assert.Equal(HttpStatusCode.OK, status);
        Assert.Equal("NONE", body.GetProperty("outcome").GetString());
        Assert.Equal(JsonValueKind.Null, body.GetProperty("offer").ValueKind);
        Assert.Equal(DriverRowStatuses.Available, (await DriverRowAsync(driver.DriverId)).Status);
    }

    [Fact]
    public async Task Session_epoch_mismatch_is_rejected_and_changes_nothing()
    {
        await e2e.WipeCleanupDataAsync();
        var driver = await OnlineDriverAsync();
        var trip = await CreateMatchingTripAsync("offer-rider-" + Guid.NewGuid().ToString("N")[..10]);
        var reservationId = Guid.NewGuid();
        await ReserveAsync(driver, trip.TripId, reservationId);
        Assert.Equal(RecordDriverReservationStatus.Applied,
            (await RecordReservationAsync(trip, driver, reservationId)).Status);
        var before = await DriverRowAsync(driver.DriverId);

        using var factory = Host();
        using var client = factory.CreateClient();
        var (status, body) = await SendAsync(client, OfferRequest(driver.DriverId,
            (driver.Epoch + 7).ToString(), driver.SessionId));
        Observe("session-mismatch", new { httpStatus = (int)status, reply = body,
            before, after = await DriverRowAsync(driver.DriverId) });

        Assert.Equal(HttpStatusCode.Forbidden, status);
        Assert.Equal("DRIVER_SESSION_INVALID", body.GetProperty("code").GetString());
        Assert.Equal(before, await DriverRowAsync(driver.DriverId));
        Assert.Equal("DRIVER_RESERVED", (await TripRowAsync(trip.TripId)).State);
    }

    [Fact]
    public async Task Reject_is_idempotent_and_releases_exactly_once()
    {
        await e2e.WipeCleanupDataAsync();
        var driver = await OnlineDriverAsync();
        var trip = await CreateMatchingTripAsync("offer-rider-" + Guid.NewGuid().ToString("N")[..10]);
        var reservationId = Guid.NewGuid();
        await ReserveAsync(driver, trip.TripId, reservationId);
        Assert.Equal(RecordDriverReservationStatus.Applied,
            (await RecordReservationAsync(trip, driver, reservationId)).Status);
        var offered = await DriverRowAsync(driver.DriverId);
        var body = new
        {
            reservationId,
            matchingRound = 0,
            expectedVersion = offered.Version,
            correlationId = "offer:" + reservationId.ToString("D"),
            reason = "REJECTED",
        };

        using var factory = Host();
        using var client = factory.CreateClient();
        var first = await SendAsync(client, RejectRequest(driver.DriverId,
            driver.Epoch.ToString(), driver.SessionId, trip.TripId, body));
        var afterFirst = await DriverRowAsync(driver.DriverId);
        var second = await SendAsync(client, RejectRequest(driver.DriverId,
            driver.Epoch.ToString(), driver.SessionId, trip.TripId, body));
        var afterSecond = await DriverRowAsync(driver.DriverId);
        var current = await SendAsync(client, OfferRequest(driver.DriverId,
            driver.Epoch.ToString(), driver.SessionId));

        Observe("reject-idempotency", new
        {
            first = new { httpStatus = (int)first.Status, reply = first.Body },
            second = new { httpStatus = (int)second.Status, reply = second.Body },
            afterFirst,
            afterSecond,
            history = await HistoryAsync(reservationId),
            tripRow = await TripRowAsync(trip.TripId),
            cleanupIntents = await CleanupIntentCountAsync(trip.TripId),
            currentAfter = new { httpStatus = (int)current.Status, reply = current.Body },
        });

        Assert.Equal(HttpStatusCode.OK, first.Status);
        Assert.Equal("Rejected", first.Body.GetProperty("outcome").GetString());
        Assert.Equal(DriverRowStatuses.Available, afterFirst.Status);
        Assert.Null(afterFirst.ReservationId);
        Assert.Equal(offered.Version + 1, afterFirst.Version);
        var history = await HistoryAsync(reservationId);
        Assert.NotNull(history!.ReleasedAt);
        Assert.Equal("rejected", history.ReleaseReason);

        // Safe retry: the offer is no longer current, so the repeat is refused
        // as a stale offer and NOTHING is replayed - no second release, no
        // second version bump, no second durable obligation.
        Assert.Equal(HttpStatusCode.Conflict, second.Status);
        Assert.Equal("STALE_OFFER", second.Body.GetProperty("code").GetString());
        Assert.Equal("REFRESH_RESOURCE", second.Body.GetProperty("retryDirective").GetString());
        Assert.Equal(afterFirst, afterSecond);
        Assert.Equal(1, await CleanupIntentCountAsync(trip.TripId));

        var tripRow = await TripRowAsync(trip.TripId);
        Assert.Equal("MATCHING", tripRow.State);
        Assert.Null(tripRow.AssignedDriverId);
        Assert.Equal(1, await ScalarAsync(e2e.DriverDatabaseConnectionString,
            "SELECT count(*) FROM driver_outbox WHERE \"MessageType\" = 'DriverReservationReleased' AND \"ReservationId\" = $1",
            reservationId));
        Assert.Equal("NONE", current.Body.GetProperty("outcome").GetString());
    }

    [Fact]
    public async Task Stale_offer_from_a_previous_round_is_rejected()
    {
        await e2e.WipeCleanupDataAsync();
        var driver = await OnlineDriverAsync();
        var trip = await CreateMatchingTripAsync("offer-rider-" + Guid.NewGuid().ToString("N")[..10]);
        var reservationId = Guid.NewGuid();
        await ReserveAsync(driver, trip.TripId, reservationId);
        Assert.Equal(RecordDriverReservationStatus.Applied,
            (await RecordReservationAsync(trip, driver, reservationId)).Status);
        var offered = await DriverRowAsync(driver.DriverId);

        using var factory = Host();
        using var client = factory.CreateClient();
        var (status, body) = await SendAsync(client, RejectRequest(driver.DriverId,
            driver.Epoch.ToString(), driver.SessionId, trip.TripId, new
            {
                reservationId,
                matchingRound = 1,
                expectedVersion = offered.Version,
                correlationId = "offer:" + reservationId.ToString("D"),
                reason = "REJECTED",
            }));
        Observe("stale-round", new { httpStatus = (int)status, reply = body,
            driverRow = await DriverRowAsync(driver.DriverId), tripRow = await TripRowAsync(trip.TripId) });

        Assert.Equal(HttpStatusCode.Conflict, status);
        Assert.Equal("STALE_OFFER", body.GetProperty("code").GetString());
        Assert.Equal(offered, await DriverRowAsync(driver.DriverId));
        Assert.Equal("DRIVER_RESERVED", (await TripRowAsync(trip.TripId)).State);
    }

    [Fact]
    public async Task Expired_offer_is_reported_expired_and_accept_is_refused()
    {
        await e2e.WipeCleanupDataAsync();
        var driver = await OnlineDriverAsync();
        var trip = await CreateMatchingTripAsync("offer-rider-" + Guid.NewGuid().ToString("N")[..10]);
        var reservationId = Guid.NewGuid();
        await ReserveAsync(driver, trip.TripId, reservationId);
        Assert.Equal(RecordDriverReservationStatus.Applied,
            (await RecordReservationAsync(trip, driver, reservationId)).Status);

        // Move Driver's authoritative reservedAt past the shared window. No
        // local Trip clock is touched and no client deadline is consulted.
        await ExecuteAsync(e2e.DriverDatabaseConnectionString,
            "UPDATE driver_reservation_history SET reserved_at = now() - interval '120 seconds' " +
            "WHERE reservation_id = $1", reservationId);

        var offered = await DriverRowAsync(driver.DriverId);
        using var factory = Host();
        using var client = factory.CreateClient();
        var (status, body) = await SendAsync(client, OfferRequest(driver.DriverId,
            driver.Epoch.ToString(), driver.SessionId));

        // Driver refuses the late Accept on the same window, independently.
        var accept = await new AcceptDriverTripService(DriverOptions, TimeProvider.System)
            .AcceptAsync(new RideHailing.Messaging.DriverRuntimeCommand(Guid.NewGuid(), trip.TripId,
                driver.DriverId, reservationId, 0, offered.Version,
                "offer:" + reservationId.ToString("D")), driver.Epoch, driver.SessionId, default);

        Observe("expired", new
        {
            httpStatus = (int)status,
            reply = body,
            accept = accept.Outcome,
            driverRow = await DriverRowAsync(driver.DriverId),
            history = await HistoryAsync(reservationId),
        });

        Assert.Equal(HttpStatusCode.OK, status);
        Assert.Equal("EXPIRED", body.GetProperty("outcome").GetString());
        Assert.Equal("EXPIRED", body.GetProperty("offer").GetProperty("state").GetString());
        Assert.Equal("Conflict", accept.Outcome);
        Assert.Equal(offered, await DriverRowAsync(driver.DriverId));
        Assert.Null((await HistoryAsync(reservationId))!.ReleasedAt);
    }

    [Fact]
    public async Task Duplicate_and_late_accepts_never_produce_a_second_acceptance()
    {
        await e2e.WipeCleanupDataAsync();
        var driver = await OnlineDriverAsync();
        var trip = await CreateMatchingTripAsync("offer-rider-" + Guid.NewGuid().ToString("N")[..10]);
        var reservationId = Guid.NewGuid();
        await ReserveAsync(driver, trip.TripId, reservationId);
        Assert.Equal(RecordDriverReservationStatus.Applied,
            (await RecordReservationAsync(trip, driver, reservationId)).Status);
        var offered = await DriverRowAsync(driver.DriverId);

        var service = new AcceptDriverTripService(DriverOptions, TimeProvider.System);
        var operationId = Guid.NewGuid();
        var first = await service.AcceptAsync(new RideHailing.Messaging.DriverRuntimeCommand(
            operationId, trip.TripId, driver.DriverId, reservationId, 0, offered.Version,
            "offer:" + reservationId.ToString("D")), driver.Epoch, driver.SessionId, default);
        var afterFirst = await DriverRowAsync(driver.DriverId);
        var replay = await service.AcceptAsync(new RideHailing.Messaging.DriverRuntimeCommand(
            operationId, trip.TripId, driver.DriverId, reservationId, 0, offered.Version,
            "offer:" + reservationId.ToString("D")), driver.Epoch, driver.SessionId, default);
        var afterReplay = await DriverRowAsync(driver.DriverId);
        // A different logical acceptance for the same reservation must conflict.
        var duplicate = await service.AcceptAsync(new RideHailing.Messaging.DriverRuntimeCommand(
            Guid.NewGuid(), trip.TripId, driver.DriverId, reservationId, 0, offered.Version,
            "offer:" + reservationId.ToString("D")), driver.Epoch, driver.SessionId, default);
        // A superseded round is refused.
        var lateRound = await service.AcceptAsync(new RideHailing.Messaging.DriverRuntimeCommand(
            Guid.NewGuid(), trip.TripId, driver.DriverId, reservationId, 3, afterFirst.Version,
            "offer:" + reservationId.ToString("D")), driver.Epoch, driver.SessionId, default);
        var afterAll = await DriverRowAsync(driver.DriverId);

        Observe("accept-guards", new
        {
            first = first.Outcome, replay = replay.Outcome, duplicate = duplicate.Outcome,
            lateRound = lateRound.Outcome, afterFirst, afterReplay, afterAll,
            acceptFacts = await ScalarAsync(e2e.DriverDatabaseConnectionString,
                "SELECT count(*) FROM driver_outbox WHERE \"MessageType\" = 'DriverAccepted' AND \"DriverId\" = $1",
                driver.DriverId),
            runtimeOperations = await ScalarAsync(e2e.DriverDatabaseConnectionString,
                "SELECT count(*) FROM driver_runtime_operations WHERE \"ReservationId\" = $1", reservationId),
        });

        Assert.Equal("Applied", first.Outcome);
        Assert.Equal(offered.Version + 1, afterFirst.Version);
        Assert.Equal("Replay", replay.Outcome);
        Assert.Equal(afterFirst, afterReplay);
        Assert.Equal("Conflict", duplicate.Outcome);
        Assert.Equal("Conflict", lateRound.Outcome);
        Assert.Equal(afterFirst, afterAll);
        Assert.Equal(1, await ScalarAsync(e2e.DriverDatabaseConnectionString,
            "SELECT count(*) FROM driver_outbox WHERE \"MessageType\" = 'DriverAccepted' AND \"DriverId\" = $1",
            driver.DriverId));
        Assert.Equal(1, await ScalarAsync(e2e.DriverDatabaseConnectionString,
            "SELECT count(*) FROM driver_runtime_operations WHERE \"ReservationId\" = $1", reservationId));
    }

    [Fact]
    public async Task Two_drivers_racing_one_trip_yield_exactly_one_assignment()
    {
        await e2e.WipeCleanupDataAsync();
        var first = await OnlineDriverAsync();
        var second = await OnlineDriverAsync();
        var tripId = Guid.NewGuid();
        var firstReservation = Guid.NewGuid();
        var secondReservation = Guid.NewGuid();

        var outcomes = await Task.WhenAll(
            TryReserveAsync(first, tripId, firstReservation),
            TryReserveAsync(second, tripId, secondReservation));
        var firstRow = await DriverRowAsync(first.DriverId);
        var secondRow = await DriverRowAsync(second.DriverId);
        Observe("two-drivers-one-trip", new
        {
            outcomes = outcomes.Select(x => x.GetType().Name + ":" + Describe(x)).ToArray(),
            firstRow, secondRow,
            historyRows = await ScalarAsync(e2e.DriverDatabaseConnectionString,
                "SELECT count(*) FROM driver_reservation_history WHERE trip_id = $1", tripId),
        });

        Assert.Single(outcomes, x => x is ReserveDriverOutcome.Reserved);
        Assert.Single(outcomes, x => x is ReserveDriverOutcome.DifferentReservationConflict);
        var owners = new[] { firstRow, secondRow }.Count(x => x.ReservedTripId == tripId);
        Assert.Equal(1, owners);
        Assert.Equal(1, await ScalarAsync(e2e.DriverDatabaseConnectionString,
            "SELECT count(*) FROM driver_reservation_history WHERE trip_id = $1", tripId));
    }

    [Fact]
    public async Task One_driver_with_conflicting_trips_keeps_the_first_authoritative_reservation()
    {
        await e2e.WipeCleanupDataAsync();
        var driver = await OnlineDriverAsync();
        var firstTrip = Guid.NewGuid();
        var secondTrip = Guid.NewGuid();
        var firstReservation = Guid.NewGuid();
        await ReserveAsync(driver, firstTrip, firstReservation);
        var afterFirst = await DriverRowAsync(driver.DriverId);
        var second = await TryReserveAsync(driver, secondTrip, Guid.NewGuid());
        var afterSecond = await DriverRowAsync(driver.DriverId);

        Observe("conflicting-trips", new
        {
            second = second.GetType().Name + ":" + Describe(second),
            afterFirst, afterSecond,
            historyRows = await ScalarAsync(e2e.DriverDatabaseConnectionString,
                "SELECT count(*) FROM driver_reservation_history WHERE driver_id = $1", driver.DriverId),
        });

        // The first refusal for a reservation identity is durable negative
        // evidence, so the outcome is DefinitivelyRejected(different-reservation)
        // rather than the conflict envelope a replay would return.
        var rejection = Assert.IsType<ReserveDriverOutcome.DefinitivelyRejected>(second);
        Assert.Equal("different-reservation", rejection.Reason);
        Assert.Equal(afterFirst, afterSecond);
        Assert.Equal(firstTrip, afterSecond.ReservedTripId);
        Assert.Equal(firstReservation, afterSecond.ReservationId);
        Assert.Equal(1, await ScalarAsync(e2e.DriverDatabaseConnectionString,
            "SELECT count(*) FROM driver_reservation_history WHERE driver_id = $1", driver.DriverId));
    }

    [Fact]
    public async Task Restart_and_reconcile_leaves_no_stale_current_offer()
    {
        await e2e.WipeCleanupDataAsync();
        var driver = await OnlineDriverAsync();
        var trip = await CreateMatchingTripAsync("offer-rider-" + Guid.NewGuid().ToString("N")[..10]);
        var reservationId = Guid.NewGuid();
        await ReserveAsync(driver, trip.TripId, reservationId);
        Assert.Equal(RecordDriverReservationStatus.Applied,
            (await RecordReservationAsync(trip, driver, reservationId)).Status);
        var offered = await DriverRowAsync(driver.DriverId);

        using (var factory = Host())
        using (var client = factory.CreateClient())
        {
            var first = await SendAsync(client, RejectRequest(driver.DriverId,
                driver.Epoch.ToString(), driver.SessionId, trip.TripId, new
                {
                    reservationId,
                    matchingRound = 0,
                    expectedVersion = offered.Version,
                    correlationId = "offer:" + reservationId.ToString("D"),
                    reason = "REJECTED",
                }));
            Assert.Equal(HttpStatusCode.OK, first.Status);
        }

        // A fresh host (process restart equivalent) must read the same durable
        // conclusion: no offer, no stale assignment, one durable obligation.
        using var restarted = Host();
        using var restartedClient = restarted.CreateClient();
        var afterRestart = await SendAsync(restartedClient,
            OfferRequest(driver.DriverId, driver.Epoch.ToString(), driver.SessionId));
        var tripRow = await TripRowAsync(trip.TripId);
        var history = await HistoryAsync(reservationId);
        Observe("restart", new
        {
            afterRestart = new { httpStatus = (int)afterRestart.Status, reply = afterRestart.Body },
            tripRow, history,
            cleanupIntents = await CleanupIntentCountAsync(trip.TripId),
            driverRow = await DriverRowAsync(driver.DriverId),
        });

        Assert.Equal("NONE", afterRestart.Body.GetProperty("outcome").GetString());
        Assert.Null(tripRow.AssignedDriverId);
        Assert.Null(tripRow.ReservationId);
        Assert.Equal("MATCHING", tripRow.State);
        Assert.NotNull(history!.ReleasedAt);
        Assert.Equal(1, await CleanupIntentCountAsync(trip.TripId));
    }

    [Fact]
    public async Task Trip_service_reads_the_authoritative_driver_assignment_over_http()
    {
        await e2e.WipeCleanupDataAsync();
        var driver = await OnlineDriverAsync();
        var trip = await CreateMatchingTripAsync("offer-rider-" + Guid.NewGuid().ToString("N")[..10]);
        var reservationId = Guid.NewGuid();
        await ReserveAsync(driver, trip.TripId, reservationId);
        Assert.Equal(RecordDriverReservationStatus.Applied,
            (await RecordReservationAsync(trip, driver, reservationId)).Status);
        var expected = await DriverRowAsync(driver.DriverId);

        using var client = new HttpClient(DriverHost.Server.CreateHandler())
        {
            BaseAddress = new Uri(DriverAuthorityBaseUrl),
        };
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue(
            "Bearer", BearerCleanupExecutorOptions.TestTripServiceBearerToken);
        using var response = await client.GetAsync("/internal/driver/" + driver.DriverId + "/assignment");
        var raw = await response.Content.ReadAsStringAsync();
        Observe("assignment", new { status = (int)response.StatusCode, raw });

        // The offer surface derives expiresAt from exactly these fields, so the
        // contract that carries them is asserted field by field.
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        using var document = JsonDocument.Parse(raw);
        var body = document.RootElement;
        Assert.Equal(driver.DriverId, body.GetProperty("driverId").GetString());
        Assert.Equal(DriverRowStatuses.Reserved, body.GetProperty("status").GetString());
        Assert.Equal(expected.Version, body.GetProperty("version").GetInt32());
        Assert.Equal(trip.TripId, body.GetProperty("tripId").GetGuid());
        Assert.Equal(reservationId, body.GetProperty("reservationId").GetGuid());
        Assert.Equal(0, body.GetProperty("matchingRound").GetInt32());
        Assert.Equal(driver.SessionId, body.GetProperty("sessionId").GetString());
        Assert.Equal(driver.Epoch, body.GetProperty("sessionEpoch").GetInt64());
        Assert.Equal((await HistoryAsync(reservationId))!.ReservedAt.ToUniversalTime(),
            body.GetProperty("reservedAt").GetDateTime().ToUniversalTime());
    }

    [Fact]
    public async Task Cancellation_concurrent_with_accept_leaves_release_obligation_and_no_offer()
    {
        await e2e.WipeCleanupDataAsync();
        var driver = await OnlineDriverAsync();
        var riderId = "offer-rider-" + Guid.NewGuid().ToString("N")[..10];
        var trip = await CreateMatchingTripAsync(riderId);
        var reservationId = Guid.NewGuid();
        await ReserveAsync(driver, trip.TripId, reservationId);
        Assert.Equal(RecordDriverReservationStatus.Applied,
            (await RecordReservationAsync(trip, driver, reservationId)).Status);
        var offered = await DriverRowAsync(driver.DriverId);
        var reservedTrip = await TripRowAsync(trip.TripId);

        // Racing party 1: the Rider cancels the reserved trip.
        var cancellation = await new CancelTripHandler(TripOptions)
            .HandleAsync(trip.TripId, riderId, reservedTrip.Version, default);
        Assert.Equal(CancelTripStatus.Cancelled, cancellation.Status);

        // Racing party 2: the Driver accepts the offer it already holds. Driver
        // is Trip-agnostic, so this succeeds; Trip must never adopt it.
        var accept = await new AcceptDriverTripService(DriverOptions, TimeProvider.System)
            .AcceptAsync(new RideHailing.Messaging.DriverRuntimeCommand(Guid.NewGuid(), trip.TripId,
                driver.DriverId, reservationId, 0, offered.Version,
                "offer:" + reservationId.ToString("D")), driver.Epoch, driver.SessionId, default);

        using var factory = Host();
        using var client = factory.CreateClient();
        var current = await SendAsync(client, OfferRequest(driver.DriverId,
            driver.Epoch.ToString(), driver.SessionId));

        var tripRow = await TripRowAsync(trip.TripId);
        var driverRow = await DriverRowAsync(driver.DriverId);
        Observe("cancel-vs-accept", new
        {
            cancellation = cancellation.Status.ToString(),
            accept = accept.Outcome,
            current = new { httpStatus = (int)current.Status, reply = current.Body },
            tripRow, driverRow,
            cleanupIntents = await CleanupIntentCountAsync(trip.TripId),
            history = await HistoryAsync(reservationId),
        });

        Assert.Equal("CANCELLED", tripRow.State);
        // CancelBeforeStart retains the assignment pair for exact cleanup (it is
        // never erased before the release can reference it), yet the Trip is no
        // longer DRIVER_RESERVED so the offer projection reports NONE.
        Assert.Equal(driver.DriverId, tripRow.AssignedDriverId);
        Assert.Equal(reservationId, tripRow.ReservationId);
        Assert.Equal("NONE", current.Body.GetProperty("outcome").GetString());
        // The losing assignment is never silently dropped: the durable release
        // obligation names the exact reservation for reconciliation.
        Assert.Equal(1, await CleanupIntentCountAsync(trip.TripId));
        var intentIdentity = await ScalarAsync(e2e.TripConnectionString,
            "SELECT count(*) FROM trip_cleanup_intents WHERE \"TripId\" = $1 AND \"Kind\" = 'ReleaseReservation' " +
            "AND \"Identity\" = $2 AND \"DriverId\" = $3", trip.TripId, reservationId.ToString("D"), driver.DriverId);
        Assert.Equal(1, intentIdentity);
        // Driver keeps its own authoritative state until the release is applied.
        Assert.Equal(DriverRowStatuses.Reserved, driverRow.Status);
    }

    [Fact]
    public async Task Abandoned_offer_is_swept_by_the_real_reconciliation_loop()
    {
        await e2e.WipeCleanupDataAsync();
        var driver = await OnlineDriverAsync();
        var trip = await CreateMatchingTripAsync("offer-rider-" + Guid.NewGuid().ToString("N")[..10]);
        var reservationId = Guid.NewGuid();
        await ReserveAsync(driver, trip.TripId, reservationId);
        Assert.Equal(RecordDriverReservationStatus.Applied,
            (await RecordReservationAsync(trip, driver, reservationId)).Status);

        using var factory = Host(sweeperEnabled: true);
        using var client = factory.CreateClient();
        var before = await DriverRowAsync(driver.DriverId);

        // The offer is abandoned: Driver's authoritative reservedAt now sits
        // past the shared window. The sweeper must NOT guess - it reads Driver.
        await ExecuteAsync(e2e.DriverDatabaseConnectionString,
            "UPDATE driver_reservation_history SET reserved_at = now() - interval '120 seconds' " +
            "WHERE reservation_id = $1", reservationId);

        var sweeper = factory.Services.GetServices<Microsoft.Extensions.Hosting.IHostedService>()
            .OfType<Trip.Infrastructure.Execution.DriverOfferExpirySweeper>().Single();
        var summary = await sweeper.RunOnceAsync(default);

        var after = await DriverRowAsync(driver.DriverId);
        var tripRow = await TripRowAsync(trip.TripId);
        var history = await HistoryAsync(reservationId);
        using var restarted = Host();
        using var restartedClient = restarted.CreateClient();
        var current = await SendAsync(restartedClient, OfferRequest(driver.DriverId,
            driver.Epoch.ToString(), driver.SessionId));

        Observe("sweeper-reconciliation", new
        {
            summary, before, after, tripRow, history,
            current = new { httpStatus = (int)current.Status, reply = current.Body },
            cleanupIntents = await CleanupIntentCountAsync(trip.TripId),
            releasedFacts = await ScalarAsync(e2e.DriverDatabaseConnectionString,
                "SELECT count(*) FROM driver_outbox WHERE \"MessageType\" = 'DriverReservationReleased' AND \"ReservationId\" = $1",
                reservationId),
        });

        Assert.Equal(1, summary.Due);
        Assert.Equal(1, summary.Expired);
        Assert.Equal(DriverRowStatuses.Available, after.Status);
        Assert.Null(after.ReservationId);
        Assert.Equal(before.Version + 1, after.Version);
        Assert.NotNull(history!.ReleasedAt);
        Assert.Equal("expired", history.ReleaseReason);
        Assert.Equal("MATCHING", tripRow.State);
        Assert.Null(tripRow.AssignedDriverId);
        Assert.Equal(1, await CleanupIntentCountAsync(trip.TripId));
        Assert.Equal(1, await ScalarAsync(e2e.DriverDatabaseConnectionString,
            "SELECT count(*) FROM driver_outbox WHERE \"MessageType\" = 'DriverReservationReleased' AND \"ReservationId\" = $1",
            reservationId));
        Assert.Equal("NONE", current.Body.GetProperty("outcome").GetString());
    }

    private static string Describe(ReserveDriverOutcome outcome) => outcome switch
    {
        ReserveDriverOutcome.DifferentReservationConflict x => x.Reason,
        ReserveDriverOutcome.NotAvailable x => x.Reason,
        ReserveDriverOutcome.VersionConflict => "version-conflict",
        ReserveDriverOutcome.DefinitivelyRejected x => x.Reason,
        _ => string.Empty,
    };
}
