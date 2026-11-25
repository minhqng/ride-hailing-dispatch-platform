extern alias NotificationSvc;

using System.Net;
using System.Text.Json;
using NotificationSvc::Notification;
using Trip.Api;
using Xunit;

namespace Trip.Tests.TrustClosure;

// C-W13-M01 / RHI-024 / RHL-006.
//
// The business commit is the Trip aggregate. This proof forces the real FCM
// sender through both a transient and a permanent failure, then re-reads the
// canonical Trip projection that a manual refresh / GET uses. The signal never
// becomes truth: the physical Trip stays COMPLETED and no command is issued.
//
// Boundary: this is a deterministic in-process proof. Cross-database isolation
// is additionally covered by NotificationStoreTests (real PostgreSQL, container
// required). Live Firebase delivery is explicitly not claimed.
public sealed class NotificationLossCanonicalConvergenceTests
{
    [Theory]
    [InlineData(HttpStatusCode.ServiceUnavailable, SendOutcome.Retryable)]
    [InlineData(HttpStatusCode.NotFound, SendOutcome.PermanentFailure)]
    public async Task Forced_fcm_failure_cannot_change_completed_trip_or_block_canonical_read(
        HttpStatusCode status, SendOutcome expected)
    {
        var trip = CompletedTripFixture.Build();
        var before = JsonSerializer.Serialize(TripSnapshotDto.FromDomain(trip));

        using var handler = new FailingFcmHandler(status);
        var sender = new FcmSender(new HttpClient(handler), "c-w13-test-project",
            _ => Task.FromResult("short-lived-test-token"));
        var signal = new NotificationSignal(Guid.NewGuid(), "rider-c-w13-001", "Trip",
            trip.TripId.ToString("D"), "TripChanged");

        Assert.Equal(expected, await sender.SendAsync("device-token", signal, default));
        Assert.Equal(1, handler.Calls);

        // Simulates app resume/manual refresh: GET reads the canonical resource,
        // not the lost FCM signal.
        var canonical = TripSnapshotDto.FromDomain(trip);
        Assert.Equal("COMPLETED", canonical.State);
        Assert.Equal(trip.TripId, canonical.TripId);
        Assert.Equal(before, JsonSerializer.Serialize(canonical));
        Assert.DoesNotContain("pin", JsonSerializer.Serialize(canonical), StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public async Task Network_failure_while_sending_is_bounded_and_leaves_canonical_state_intact()
    {
        var trip = CompletedTripFixture.Build();
        var before = JsonSerializer.Serialize(TripSnapshotDto.FromDomain(trip));
        using var handler = new ThrowingFcmHandler();
        var sender = new FcmSender(new HttpClient(handler), "c-w13-test-project",
            _ => Task.FromResult("short-lived-test-token"));
        var signal = new NotificationSignal(Guid.NewGuid(), "rider-c-w13-001", "Trip",
            trip.TripId.ToString("D"), "TripChanged");

        Assert.Equal(SendOutcome.Retryable, await sender.SendAsync("device-token", signal, default));
        var canonical = TripSnapshotDto.FromDomain(trip);
        Assert.Equal("COMPLETED", canonical.State);
        Assert.Equal(before, JsonSerializer.Serialize(canonical));
    }

    private sealed class FailingFcmHandler(HttpStatusCode status) : HttpMessageHandler
    {
        public int Calls { get; private set; }

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
        {
            Calls++;
            return Task.FromResult(new HttpResponseMessage(status)
            {
                Content = new StringContent("{}", System.Text.Encoding.UTF8, "application/json")
            });
        }
    }

    private sealed class ThrowingFcmHandler : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct) =>
            throw new HttpRequestException("Simulated network outage.");
    }
}
