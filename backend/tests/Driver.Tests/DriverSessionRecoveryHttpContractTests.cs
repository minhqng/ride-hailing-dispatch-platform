using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Driver.Infrastructure.Persistence;
using Driver.Tests.Integration;

namespace Driver.Tests;

// Uses only pre-repair types and raw wire DTOs, so this same test can prove
// the missing recovery contract on an isolated pre-repair checkout.
[Collection(DriverPostgresCollection.Name)]
public sealed class DriverSessionRecoveryHttpContractTests(DriverPostgresFixture pg) : IAsyncLifetime
{
    private readonly RedisTestHost redis = new();
    public Task InitializeAsync() => redis.InitializeAsync();
    public Task DisposeAsync() => redis.DisposeAsync();

    [Fact]
    public async Task Explicit_recovery_allows_returning_driver_but_ordinary_cross_session_commands_do_not()
    {
        var id = "http-session-" + Guid.NewGuid().ToString("N");
        await using (var db = new DriverDbContext(pg.PgOptions()))
        {
            db.Drivers.Add(DriverRecord.Create(id, "OFFLINE", 0, null, null, DateTime.UtcNow));
            await db.SaveChangesAsync();
        }
        using var factory = new DriverApiFactory(redis.Mux, pg.ConnectionString);
        using var client = factory.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", id);
        client.DefaultRequestHeaders.Add("X-Test-Role", "Driver");
        object Online(string session, long sequence, long epoch = 0) => new
        {
            deviceSessionId = session, sequenceNo = sequence, messageId = Guid.NewGuid().ToString(),
            lat = 10.76, lon = 106.66, capturedAt = DateTime.UtcNow, accuracyMeters = 5, sessionEpoch = epoch
        };
        Assert.Equal(HttpStatusCode.OK, (await client.PostAsJsonAsync("/driver/go-online", Online("original", 0))).StatusCode);
        Assert.Equal(HttpStatusCode.OK, (await client.PostAsJsonAsync("/driver/go-offline", new
        { deviceSessionId = "original", sequenceNo = 1, messageId = "offline" })).StatusCode);
        Assert.Equal(HttpStatusCode.Conflict, (await client.PostAsJsonAsync("/driver/go-online", Online("replacement", 0))).StatusCode);
        var requestId = Guid.NewGuid();
        var body = new { requestId, expectedEpoch = 0, expectedVersion = 2 };
        using var recovery = await client.PostAsJsonAsync("/driver/session-recoveries", body);
        Assert.Equal(HttpStatusCode.OK, recovery.StatusCode);
        var grant = await recovery.Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal(1, grant.GetProperty("epoch").GetInt64());
        var session = grant.GetProperty("sessionId").GetString()!;
        Assert.True(Guid.TryParse(session, out _));
        var read = await client.GetFromJsonAsync<JsonElement>("/driver/state");
        Assert.Equal(1, read.GetProperty("sessionEpoch").GetInt64());
        Assert.Equal(2, read.GetProperty("version").GetInt32());
        using var lookup = await client.GetAsync($"/driver/session-recoveries/{requestId}");
        Assert.Equal(HttpStatusCode.OK, lookup.StatusCode);
        var found = await lookup.Content.ReadFromJsonAsync<JsonElement>();
        Assert.Equal(grant.GetRawText(), found.GetRawText());
        Assert.Equal(HttpStatusCode.OK, (await client.PostAsJsonAsync("/driver/go-online", Online(session, 0, 1))).StatusCode);
        Assert.Equal(HttpStatusCode.Conflict, (await client.PostAsJsonAsync("/driver/go-offline", new
        { deviceSessionId = "original", sequenceNo = 100, messageId = "stale" })).StatusCode);
        using var next = await client.PostAsJsonAsync("/driver/session-recoveries", new { requestId = Guid.NewGuid(), expectedEpoch = 1, expectedVersion = 3 });
        Assert.Equal(HttpStatusCode.OK, next.StatusCode);
        Assert.Equal(HttpStatusCode.Conflict, (await client.GetAsync($"/driver/session-recoveries/{requestId}")).StatusCode);
        Assert.Equal(HttpStatusCode.Conflict, (await client.PostAsJsonAsync("/driver/session-recoveries", body)).StatusCode);
    }

    [Fact]
    public async Task Missing_production_bearer_scheme_does_not_trust_test_headers_or_an_arbitrary_session()
    {
        using var production = new Microsoft.AspNetCore.Mvc.Testing.WebApplicationFactory<Program>();
        using var client = production.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", "untrusted-owner");
        client.DefaultRequestHeaders.Add("X-Test-Role", "Driver");
        Assert.Equal(HttpStatusCode.Unauthorized, (await client.PostAsJsonAsync("/driver/session-recoveries", new
        { requestId = Guid.NewGuid(), expectedEpoch = 0, expectedVersion = 0 })).StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized, (await client.GetAsync($"/driver/session-recoveries/{Guid.NewGuid()}")).StatusCode);
    }

    [Fact]
    public async Task Recovery_routes_require_Driver_principal_and_lookup_never_exposes_other_owner()
    {
        var id = "http-owner-" + Guid.NewGuid().ToString("N");
        await DriverSeed.SeedAvailableAsync(pg.PgOptions(), id, 0);
        using var factory = new DriverApiFactory(redis.Mux, pg.ConnectionString);
        var requestId = Guid.NewGuid();
        var request = new { requestId, expectedEpoch = 0, expectedVersion = 0 };
        using var anonymous = factory.CreateClient();
        Assert.Equal(HttpStatusCode.Unauthorized, (await anonymous.PostAsJsonAsync("/driver/session-recoveries", request)).StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized, (await anonymous.GetAsync($"/driver/session-recoveries/{requestId}")).StatusCode);
        using var wrongRole = factory.CreateClient();
        wrongRole.DefaultRequestHeaders.Add("X-Test-Sub", id);
        wrongRole.DefaultRequestHeaders.Add("X-Test-Role", "Rider");
        Assert.Equal(HttpStatusCode.Forbidden, (await wrongRole.PostAsJsonAsync("/driver/session-recoveries", request)).StatusCode);
        using var owner = factory.CreateClient();
        owner.DefaultRequestHeaders.Add("X-Test-Sub", id);
        owner.DefaultRequestHeaders.Add("X-Test-Role", "Driver");
        Assert.Equal(HttpStatusCode.OK, (await owner.PostAsJsonAsync("/driver/session-recoveries", request)).StatusCode);
        using var other = factory.CreateClient();
        other.DefaultRequestHeaders.Add("X-Test-Sub", "other-" + id);
        other.DefaultRequestHeaders.Add("X-Test-Role", "Driver");
        Assert.Equal(HttpStatusCode.NotFound, (await other.GetAsync($"/driver/session-recoveries/{requestId}")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await owner.GetAsync($"/driver/session-recoveries/{Guid.NewGuid()}")).StatusCode);
    }
}
