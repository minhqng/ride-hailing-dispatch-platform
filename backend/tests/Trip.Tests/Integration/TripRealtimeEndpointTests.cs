using System.Net;
using System.Text.Json;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;
using Trip.Api;

namespace Trip.Tests.Integration;

// Host-level proofs over the real Program pipeline and the test-only auth
// scheme, with a fake snapshot source instead of PostgreSQL. This keeps the
// suite Docker-free while still exercising the authorization policies, the
// stable error envelopes, ownership scoping, SSE headers and first-frame
// framing. Stream timing/state transitions live in TripSnapshotStreamTests.
public sealed class TripRealtimeEndpointTests : IDisposable
{
    private static readonly Guid TripId = Guid.Parse("22222222-2222-2222-2222-222222222222");
    private const string Owner = "rider-realtime-owner";
    private const string OtherRider = "rider-realtime-other";
    private const string AssignedDriver = "driver-realtime-assigned";
    private const string OtherDriver = "driver-realtime-other";

    private readonly TripApiFactory _factory = new();

    public void Dispose() => _factory.Dispose();

    [Fact]
    public async Task rider_owner_receives_snapshot_frame_and_sse_headers()
    {
        var source = new FakeSource();
        using var host = Host(source);
        using var client = Client(host, Owner, "Rider");

        using var response = await client.GetAsync($"/rides/{TripId}/events");

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal("text/event-stream", response.Content.Headers.ContentType?.MediaType);
        Assert.Equal("no-store", response.Headers.CacheControl?.ToString());
        Assert.Equal("no", response.Headers.GetValues("X-Accel-Buffering").Single());

        var body = await response.Content.ReadAsStringAsync();
        Assert.StartsWith("event: snapshot\ndata: ", body);
        Assert.EndsWith("\n\n", body);

        var data = body["event: snapshot\ndata: ".Length..].TrimEnd('\n');
        using var json = JsonDocument.Parse(data);
        Assert.Equal(TripId, json.RootElement.GetProperty("tripId").GetGuid());
        Assert.Equal(1, json.RootElement.GetProperty("statusVersion").GetInt64());
        // No PIN or credential material may appear in the snapshot contract.
        Assert.False(json.RootElement.TryGetProperty("pin", out _));
        Assert.False(json.RootElement.TryGetProperty("pinProtected", out _));
        Assert.False(json.RootElement.TryGetProperty("signingKey", out _));
        Assert.DoesNotContain("pinProtected", body, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public async Task unauthenticated_rider_events_is_401_without_touching_source()
    {
        var source = new FakeSource();
        using var host = Host(source);
        using var client = Client(host, null, null);

        using var response = await client.GetAsync($"/rides/{TripId}/events");

        Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
        Assert.Equal("UNAUTHENTICATED", await CodeAsync(response));
        Assert.Equal(0, source.Reads);
    }

    [Fact]
    public async Task foreign_rider_events_is_404_like_the_snapshot_read()
    {
        var source = new FakeSource();
        using var host = Host(source);
        using var client = Client(host, OtherRider, "Rider");

        using var response = await client.GetAsync($"/rides/{TripId}/events");

        Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
        Assert.Equal("ACTIVE_TRIP_NOT_FOUND", await CodeAsync(response));
        Assert.Equal(1, source.Reads);
    }

    [Fact]
    public async Task rider_role_is_required_on_rider_events()
    {
        var source = new FakeSource();
        using var host = Host(source);
        using var client = Client(host, Owner, "Driver");

        using var response = await client.GetAsync($"/rides/{TripId}/events");

        Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
        Assert.Equal(0, source.Reads);
    }

    [Fact]
    public async Task assigned_driver_receives_snapshot_frame()
    {
        var source = new FakeSource();
        using var host = Host(source);
        using var client = Client(host, AssignedDriver, "Driver");

        using var response = await client.GetAsync($"/driver/rides/{TripId}/events");

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal("text/event-stream", response.Content.Headers.ContentType?.MediaType);
        Assert.StartsWith("event: snapshot\ndata: ", await response.Content.ReadAsStringAsync());
    }

    [Fact]
    public async Task other_driver_events_is_404_like_the_snapshot_read()
    {
        var source = new FakeSource();
        using var host = Host(source);
        using var client = Client(host, OtherDriver, "Driver");

        using var response = await client.GetAsync($"/driver/rides/{TripId}/events");

        Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
        Assert.Equal("ACTIVE_TRIP_NOT_FOUND", await CodeAsync(response));
        Assert.Equal(1, source.Reads);
    }

    [Fact]
    public async Task unauthenticated_driver_events_is_401()
    {
        var source = new FakeSource();
        using var host = Host(source);
        using var client = Client(host, null, null);

        using var response = await client.GetAsync($"/driver/rides/{TripId}/events");

        Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
        Assert.Equal("UNAUTHENTICATED", await CodeAsync(response));
        Assert.Equal(0, source.Reads);
    }

    [Fact]
    public async Task driver_role_is_required_on_driver_events()
    {
        var source = new FakeSource();
        using var host = Host(source);
        using var client = Client(host, AssignedDriver, "Rider");

        using var response = await client.GetAsync($"/driver/rides/{TripId}/events");

        Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
        Assert.Equal(0, source.Reads);
    }

    private WebApplicationFactory<Program> Host(ITripSnapshotStreamSource source) =>
        _factory.WithWebHostBuilder(builder =>
            builder.ConfigureTestServices(services =>
            {
                services.RemoveAll<ITripSnapshotStreamSource>();
                services.AddSingleton(source);
            }));

    private static HttpClient Client(
        WebApplicationFactory<Program> host, string? subject, string? role)
    {
        var client = host.CreateClient();
        if (subject is not null) client.DefaultRequestHeaders.Add("X-Test-Sub", subject);
        if (role is not null) client.DefaultRequestHeaders.Add("X-Test-Role", role);
        return client;
    }

    private static async Task<string> CodeAsync(HttpResponseMessage response)
    {
        using var json = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        return json.RootElement.GetProperty("code").GetString() ?? string.Empty;
    }

    // Terminal (COMPLETED) snapshots keep the host response finite: the
    // stream emits one frame then closes, so this test does not wait for the
    // production ten-minute bound.
    private sealed class FakeSource : ITripSnapshotStreamSource
    {
        public int Reads { get; private set; }

        public Task<TripSnapshotDto?> ReadForRiderAsync(
            Guid tripId, string riderId, CancellationToken ct)
        {
            Reads++;
            return Task.FromResult<TripSnapshotDto?>(
                tripId == TripId && riderId == Owner ? Snapshot() : null);
        }

        public Task<TripSnapshotDto?> ReadForDriverAsync(
            Guid tripId, string driverId, CancellationToken ct)
        {
            Reads++;
            return Task.FromResult<TripSnapshotDto?>(
                tripId == TripId && driverId == AssignedDriver ? Snapshot() : null);
        }

        private static TripSnapshotDto Snapshot() => new(
            TripId,
            "COMPLETED",
            1,
            new GeoDto(10.772, 106.698),
            new GeoDto(10.818, 106.652),
            new FareDto(50_000, "VND", "p0-v1", DateTime.UnixEpoch),
            0,
            null,
            null,
            false,
            DateTime.UnixEpoch,
            DateTime.UnixEpoch);
    }
}
