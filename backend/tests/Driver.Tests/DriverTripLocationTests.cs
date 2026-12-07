using System.Net;
using System.Net.Http.Json;
using Driver.Application;
using Driver.Domain;
using Driver.Infrastructure;
using Driver.Infrastructure.Persistence;
using Driver.Tests.Integration;
using Microsoft.EntityFrameworkCore;

namespace Driver.Tests;

[Collection(DriverPostgresCollection.Name)]
public sealed class DriverTripLocationTests(DriverPostgresFixture pg) : IAsyncLifetime
{
    private readonly RedisTestHost redis = new();
    public Task InitializeAsync() => redis.InitializeAsync();
    public Task DisposeAsync() => redis.DisposeAsync();

    private DriverLocationIngressService Ingress() => new(pg.PgOptions(), redis.Updater, TimeProvider.System);
    private DriverSessionRecoveryService Recovery() => new(pg.PgOptions(), TimeProvider.System, redis.Updater);

    private async Task<string> Seed(string status = DriverRowStatuses.OnTrip)
    {
        var id = "trip-location-" + Guid.NewGuid().ToString("N");
        var assigned = status is DriverRowStatuses.Reserved or DriverRowStatuses.OnTrip;
        await using var db = new DriverDbContext(pg.PgOptions());
        db.Drivers.Add(DriverRecord.Create(id, status, 9,
            assigned ? Guid.NewGuid() : null, assigned ? Guid.NewGuid() : null, DateTime.UtcNow));
        await db.SaveChangesAsync();
        return id;
    }

    private static LocationSample Sample(string session, long sequence) =>
        new(Guid.NewGuid().ToString("N"), session, sequence, DateTime.UtcNow, 10.76, 106.66, 5);

    [Fact]
    public async Task Http_on_trip_location_requires_driver_role_and_current_session_and_never_grants_geo()
    {
        var id = await Seed();
        var grant = (await Recovery().RecoverAsync(id, new(Guid.NewGuid(), 0, 9))).Grant!;
        object Body(string session) => new
        {
            deviceSessionId = session, sessionEpoch = grant.Epoch, sequenceNo = 0L,
            messageId = "http-trip-location", capturedAt = DateTime.UtcNow,
            lat = 10.76, lon = 106.66, accuracyMeters = 5,
        };
        using var factory = new DriverApiFactory(redis.Mux, pg.ConnectionString);
        using var anonymous = factory.CreateClient();
        using var anonymousResponse = await anonymous.PostAsJsonAsync("/driver/location", Body(grant.SessionId));
        Assert.Equal(HttpStatusCode.Unauthorized, anonymousResponse.StatusCode);
        using var rider = factory.CreateClient();
        rider.DefaultRequestHeaders.Add("X-Test-Sub", id);
        rider.DefaultRequestHeaders.Add("X-Test-Role", "Rider");
        using var riderResponse = await rider.PostAsJsonAsync("/driver/location", Body(grant.SessionId));
        Assert.Equal(HttpStatusCode.Forbidden, riderResponse.StatusCode);
        using var client = factory.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", id);
        client.DefaultRequestHeaders.Add("X-Test-Role", "Driver");
        using var stale = await client.PostAsJsonAsync("/driver/location", Body("forged"));
        Assert.Equal(HttpStatusCode.Conflict, stale.StatusCode);
        using var accepted = await client.PostAsJsonAsync("/driver/location", Body(grant.SessionId));
        Assert.Equal(HttpStatusCode.OK, accepted.StatusCode);
        var response = await accepted.Content.ReadFromJsonAsync<System.Text.Json.JsonElement>();
        Assert.Equal("APPLIED", response.GetProperty("code").GetString());
        Assert.Equal("ON_TRIP", response.GetProperty("state").GetProperty("status").GetString());
        Assert.Equal(9, response.GetProperty("state").GetProperty("version").GetInt32());
        Assert.Null(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));
        await using var db = new DriverDbContext(pg.PgOptions());
        var row = await db.Drivers.SingleAsync(r => r.DriverId == id);
        Assert.Equal("http-trip-location", row.LocationMessageId);
        Assert.Equal(DriverRowStatuses.OnTrip, row.Status);
        Assert.Equal(9, row.Version);
    }

    [Fact]
    public async Task OnTrip_persists_tracking_without_changing_business_state_and_retry_repairs_projection()
    {
        var id = await Seed();
        await using var db = new DriverDbContext(pg.PgOptions());
        var before = await db.Drivers.AsNoTracking().SingleAsync(r => r.DriverId == id);
        var grant = (await Recovery().RecoverAsync(id, new(Guid.NewGuid(), 0, 9))).Grant!;
        var sample = Sample(grant.SessionId, 0);
        var result = await Ingress().AcceptAsync(id, sample, grant.Epoch);
        Assert.Equal(DriverLocationIngressStatus.Accepted, result.Status);
        Assert.Equal(DriverStatus.OnTrip, result.State!.Status);
        Assert.Equal(ProjectionResult.Applied, result.Projection!.Result);
        Assert.Null(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));

        var after = await db.Drivers.AsNoTracking().SingleAsync(r => r.DriverId == id);
        Assert.Equal(before.Status, after.Status);
        Assert.Equal(before.Version, after.Version);
        Assert.Equal(before.ReservationId, after.ReservationId);
        Assert.Equal(before.ReservedTripId, after.ReservedTripId);
        Assert.Equal(before.UpdatedAt, after.UpdatedAt);
        Assert.Equal(sample.SequenceNo, after.LocationSequenceNo);
        Assert.Equal(sample.MessageId, after.LocationMessageId);
        Assert.Equal(sample.Lat, after.LocationLat);
        Assert.Equal(sample.Lon, after.LocationLon);
        Assert.Equal(sample.AccuracyMeters, after.LocationAccuracyMeters);
        var utc = sample.CapturedAt.ToUniversalTime();
        Assert.Equal(new DateTime(utc.Ticks - utc.Ticks % 10, DateTimeKind.Utc), after.LocationCapturedAt);

        await redis.Db.KeyDeleteAsync(redis.MetaKey(id));
        var retry = await Ingress().AcceptAsync(id, sample, grant.Epoch);
        Assert.Equal(DriverLocationIngressStatus.Accepted, retry.Status);
        Assert.Equal(ProjectionResult.Applied, retry.Projection!.Result);
        Assert.Equal("ON_TRIP", await redis.Db.HashGetAsync(redis.MetaKey(id), "derivedStatus"));
        Assert.Null(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));
    }

    [Fact]
    public async Task OnTrip_rejects_wrong_epoch_forged_and_retired_sessions_without_persisting_sample()
    {
        var id = await Seed();
        var grant = (await Recovery().RecoverAsync(id, new(Guid.NewGuid(), 0, 9))).Grant!;
        Assert.Equal(DriverLocationIngressStatus.Stale,
            (await Ingress().AcceptAsync(id, Sample(grant.SessionId, 0), 0)).Status);
        Assert.Equal(DriverLocationIngressStatus.Stale,
            (await Ingress().AcceptAsync(id, Sample("forged", 0), grant.Epoch)).Status);
        var current = (await Recovery().RecoverAsync(id, new(Guid.NewGuid(), grant.Epoch, 9))).Grant!;
        Assert.Equal(DriverLocationIngressStatus.Stale,
            (await Ingress().AcceptAsync(id, Sample(grant.SessionId, 100), grant.Epoch)).Status);
        await using var db = new DriverDbContext(pg.PgOptions());
        var row = await db.Drivers.AsNoTracking().SingleAsync(r => r.DriverId == id);
        Assert.Null(row.LocationSequenceNo);
        Assert.Equal(9, row.Version);
        Assert.Equal(DriverLocationIngressStatus.Accepted,
            (await Ingress().AcceptAsync(id, Sample(current.SessionId, 0), current.Epoch)).Status);
        Assert.Null(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));
    }

    [Fact]
    public async Task OnTrip_keeps_sequence_sample_identity_and_state_timestamp_guards()
    {
        var id = await Seed();
        var grant = (await Recovery().RecoverAsync(id, new(Guid.NewGuid(), 0, 9))).Grant!;
        var sample = Sample(grant.SessionId, 1);
        Assert.Equal(DriverLocationIngressStatus.Accepted,
            (await Ingress().AcceptAsync(id, sample, grant.Epoch)).Status);
        Assert.Equal(DriverLocationIngressStatus.Stale,
            (await Ingress().AcceptAsync(id, sample with { Lat = 10.77 }, grant.Epoch)).Status);
        Assert.Equal(DriverLocationIngressStatus.Stale,
            (await Ingress().AcceptAsync(id, Sample(grant.SessionId, 0), grant.Epoch)).Status);
        Assert.Equal(DriverLocationIngressStatus.StaleFix,
            (await Ingress().AcceptAsync(id, Sample(grant.SessionId, 2) with { CapturedAt = DateTime.UtcNow.AddDays(-1) }, grant.Epoch)).Status);
        await using var db = new DriverDbContext(pg.PgOptions());
        var row = await db.Drivers.AsNoTracking().SingleAsync(r => r.DriverId == id);
        Assert.Equal(sample.MessageId, row.LocationMessageId);
        Assert.Equal(1, row.LocationSequenceNo);
        Assert.Equal(9, row.Version);
    }

    [Theory]
    [InlineData(DriverRowStatuses.Offline)]
    public async Task Offline_still_rejects_a_valid_current_session(string status)
    {
        // contracts/01 §11.2: no silent offline background tracking.
        var id = await Seed(status);
        var grant = (await Recovery().RecoverAsync(id, new(Guid.NewGuid(), 0, 9))).Grant!;
        Assert.Equal(DriverLocationIngressStatus.StateConflict,
            (await Ingress().AcceptAsync(id, Sample(grant.SessionId, 0), grant.Epoch)).Status);
        await using var db = new DriverDbContext(pg.PgOptions());
        var row = await db.Drivers.SingleAsync(r => r.DriverId == id);
        Assert.Null(row.LocationSequenceNo);
        Assert.Equal(status, row.Status);
        Assert.Equal(9, row.Version);
        Assert.Null(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));
    }

    // contracts/01 §10.4 (state and location are separate dimensions) and §6.14
    // (accepted location order + consistent GEO recomputation): a RESERVED
    // Driver may advance location metadata under the existing fences while its
    // derived status stays RESERVED, GEO stays absent, and the reservation,
    // assignment and version are untouched.
    [Fact]
    public async Task Reserved_location_sample_advances_only_metadata_and_never_geo_or_assignment()
    {
        var id = await Seed(DriverRowStatuses.Reserved);
        Guid reservationId, tripId;
        long epoch;
        await using (var seed = new DriverDbContext(pg.PgOptions()))
        {
            var seeded = await seed.Drivers.AsNoTracking().SingleAsync(r => r.DriverId == id);
            reservationId = seeded.ReservationId!.Value;
            tripId = seeded.ReservedTripId!.Value;
        }
        var grant = (await Recovery().RecoverAsync(id, new(Guid.NewGuid(), 0, 9))).Grant!;
        epoch = grant.Epoch;
        // The Redis row must already be RESERVED at the authoritative revision,
        // exactly as the reserve transition projects it (GEO absent).
        Assert.Equal(ProjectionResult.Applied, (await redis.Updater.UpdateAsync(
            id, DriverStatus.Reserved, 9, Sample(grant.SessionId, 0), default, epoch)).Result);
        Assert.Null(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));

        // Microsecond-aligned so the durable and projected capture times are the
        // same authoritative device value.
        var capturedAt = new DateTime(DateTime.UtcNow.Ticks / 10 * 10, DateTimeKind.Utc);
        var sample = Sample(grant.SessionId, 1) with { CapturedAt = capturedAt, Lat = 10.771, Lon = 106.699 };
        var accepted = await Ingress().AcceptAsync(id, sample, epoch);
        Assert.Equal(DriverLocationIngressStatus.Accepted, accepted.Status);
        Assert.Equal(DriverStatus.Reserved, accepted.State!.Status);
        Assert.Equal(9, accepted.State.Version);
        Assert.Equal(ProjectionResult.Applied, accepted.Projection!.Result);

        await using (var db = new DriverDbContext(pg.PgOptions()))
        {
            var row = await db.Drivers.AsNoTracking().SingleAsync(r => r.DriverId == id);
            // Metadata advanced with the original device capture time...
            Assert.Equal(sample.MessageId, row.LocationMessageId);
            Assert.Equal(1, row.LocationSequenceNo);
            Assert.Equal(10.771, row.LocationLat);
            Assert.Equal(106.699, row.LocationLon);
            Assert.Equal(capturedAt, row.LocationCapturedAt);
            // ...and nothing else did.
            Assert.Equal(DriverRowStatuses.Reserved, row.Status);
            Assert.Equal(9, row.Version);
            Assert.Equal(reservationId, row.ReservationId);
            Assert.Equal(tripId, row.ReservedTripId);
        }
        var meta = await redis.Db.HashGetAllAsync(redis.MetaKey(id));
        Assert.Equal("RESERVED", meta.Single(x => x.Name == "derivedStatus").Value.ToString());
        Assert.Equal("9", meta.Single(x => x.Name == "aggregateVersion").Value.ToString());
        Assert.Equal("1", meta.Single(x => x.Name == "sequenceNo").Value.ToString());
        // Stored capturedAt is the authoritative device capture time, never the
        // server receipt time.
        Assert.Equal(capturedAt, DateTime.Parse(
            meta.Single(x => x.Name == "capturedAt").Value.ToString(),
            System.Globalization.CultureInfo.InvariantCulture,
            System.Globalization.DateTimeStyles.AdjustToUniversal));
        // contracts/01 §10.4: a location sample never resurrects RESERVED into GEO.
        Assert.Null(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));

        // The existing fences still apply to RESERVED: superseded session,
        // stale sequence and duplicate-with-divergent-content.
        Assert.Equal(DriverLocationIngressStatus.Stale,
            (await Ingress().AcceptAsync(id, Sample(grant.SessionId, 2), epoch + 1)).Status);
        Assert.Equal(DriverLocationIngressStatus.Stale,
            (await Ingress().AcceptAsync(id, Sample("superseded-session", 3), epoch)).Status);
        Assert.Equal(DriverLocationIngressStatus.Stale,
            (await Ingress().AcceptAsync(id, Sample(grant.SessionId, 1), epoch)).Status);
        Assert.Equal(DriverLocationIngressStatus.Stale,
            (await Ingress().AcceptAsync(id, sample with { Lat = 10.9 }, epoch)).Status);
        // Dispatch/assignment never changes and GEO never returns.
        await using (var db = new DriverDbContext(pg.PgOptions()))
        {
            var row = await db.Drivers.AsNoTracking().SingleAsync(r => r.DriverId == id);
            Assert.Equal(DriverRowStatuses.Reserved, row.Status);
            Assert.Equal(reservationId, row.ReservationId);
            Assert.Equal(tripId, row.ReservedTripId);
            Assert.Equal(1, row.LocationSequenceNo);
            Assert.Equal(sample.MessageId, row.LocationMessageId);
        }
        Assert.Null(await redis.Db.SortedSetScoreAsync(redis.GeoKey, id));
    }
}
