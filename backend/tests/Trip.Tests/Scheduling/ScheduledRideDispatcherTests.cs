using Microsoft.Extensions.Logging.Abstractions;
using Trip.Application;
using Trip.Application.Scheduling;
using Trip.Domain;
using Xunit;

namespace Trip.Tests.Scheduling;

// Worker transition logic over the persistence port, with no database and no
// real CreateRideHandler. Proves claim -> success/failure settling and the
// three-attempt bound.
public sealed class ScheduledRideDispatcherTests
{
    private static readonly DateTime Now = new(2026, 12, 7, 10, 0, 0, DateTimeKind.Utc);

    private sealed class FakeCreator : IScheduledRideTripCreator
    {
        public int Calls { get; private set; }

        public ScheduledRide? LastRide { get; private set; }

        public Func<ScheduledRide, CreateRideResult> Result { get; set; } =
            ride => CreateRideResult.Created(NewTrip(ride));

        public Task<CreateRideResult> CreateAsync(
            ScheduledRide ride, DateTime nowUtc, CancellationToken cancellationToken)
        {
            Calls++;
            LastRide = ride;
            return Task.FromResult(Result(ride));
        }
    }

    private static Trip.Domain.Trip NewTrip(ScheduledRide ride) =>
        Trip.Domain.Trip.Create(
            Guid.NewGuid(),
            ride.RiderId,
            ride.Pickup,
            ride.Dropoff,
            new FareSnapshot(100_000, "VND", "p1-v1", ride.CreatedAt),
            ride.CreatedAt,
            ride.ServiceTier,
            ride.PaymentMethod,
            ride.Stops);

    private static ScheduledRide DueRide(
        string rider = "rider-dispatch",
        int attempts = 0,
        DateTime? scheduledAt = null) => new(
        Guid.NewGuid(),
        rider,
        new GeoPoint(10.772, 106.698),
        new GeoPoint(10.818, 106.652),
        Array.Empty<GeoPoint>(),
        "CAR",
        "CASH",
        PromoCode: "toi10",
        scheduledAt ?? Now.AddMinutes(-1),
        ScheduledRideStatus.Pending,
        TripId: null,
        attempts,
        LastError: null,
        Now.AddMinutes(-10),
        Now.AddMinutes(-10));

    private static ScheduledRideDispatcher Dispatcher(
        InMemoryScheduledRideStore store, FakeCreator creator) =>
        new(store, creator, NullLogger<ScheduledRideDispatcher>.Instance);

    [Fact]
    public async Task DuePendingRide_IsClaimed_PricedAndDispatchedOnce()
    {
        var store = new InMemoryScheduledRideStore();
        var ride = DueRide();
        store.Seed(ride);
        var creator = new FakeCreator();
        var dispatcher = Dispatcher(store, creator);

        Assert.True(await dispatcher.DispatchOnceAsync(Now));
        Assert.False(await dispatcher.DispatchOnceAsync(Now.AddSeconds(1)));

        var stored = store.Get(ride.ScheduledRideId)!;
        Assert.Equal(ScheduledRideStatus.Dispatched, stored.Status);
        Assert.NotNull(stored.TripId);
        Assert.Equal(1, stored.Attempts);
        Assert.Null(stored.LastError);
        Assert.Equal(1, creator.Calls);
        Assert.Equal("CAR", creator.LastRide!.ServiceTier);
        Assert.Equal("toi10", creator.LastRide.PromoCode);
    }

    [Fact]
    public async Task ReplayResult_IsStillMarkedDispatched()
    {
        var store = new InMemoryScheduledRideStore();
        var ride = DueRide();
        store.Seed(ride);
        var creator = new FakeCreator
        {
            Result = current => CreateRideResult.Replay(NewTrip(current)),
        };
        var dispatcher = Dispatcher(store, creator);

        Assert.True(await dispatcher.DispatchOnceAsync(Now));
        var stored = store.Get(ride.ScheduledRideId)!;
        Assert.Equal(ScheduledRideStatus.Dispatched, stored.Status);
        Assert.NotNull(stored.TripId);
    }

    [Fact]
    public async Task ActiveTrip_SkipsCreation_RetriesThreeTimes_ThenFails()
    {
        var store = new InMemoryScheduledRideStore();
        var rider = "rider-active";
        var ride = DueRide(rider);
        store.Seed(ride);
        store.SetActiveTrip(rider, active: true);
        var creator = new FakeCreator();
        var dispatcher = Dispatcher(store, creator);

        Assert.True(await dispatcher.DispatchOnceAsync(Now));
        Assert.Equal(ScheduledRideStatus.Pending, store.Get(ride.ScheduledRideId)!.Status);

        Assert.True(await dispatcher.DispatchOnceAsync(Now.AddSeconds(31)));
        Assert.Equal(ScheduledRideStatus.Pending, store.Get(ride.ScheduledRideId)!.Status);

        Assert.True(await dispatcher.DispatchOnceAsync(Now.AddSeconds(62)));
        var stored = store.Get(ride.ScheduledRideId)!;
        Assert.Equal(ScheduledRideStatus.Failed, stored.Status);
        Assert.Equal(3, stored.Attempts);
        Assert.Contains("active Trip", stored.LastError ?? string.Empty);
        Assert.Equal(0, creator.Calls);

        // FAILED is terminal: no further claim.
        Assert.False(await dispatcher.DispatchOnceAsync(Now.AddMinutes(5)));
    }

    [Fact]
    public async Task PricingFailure_RetriesThreeTimes_ThenFailsWithLastError()
    {
        var store = new InMemoryScheduledRideStore();
        var ride = DueRide();
        store.Seed(ride);
        var creator = new FakeCreator
        {
            Result = _ => CreateRideResult.PricingUnavailable("ROUTE_UNAVAILABLE"),
        };
        var dispatcher = Dispatcher(store, creator);

        Assert.True(await dispatcher.DispatchOnceAsync(Now));
        Assert.Equal(ScheduledRideStatus.Pending, store.Get(ride.ScheduledRideId)!.Status);
        Assert.True(await dispatcher.DispatchOnceAsync(Now.AddSeconds(31)));
        Assert.True(await dispatcher.DispatchOnceAsync(Now.AddSeconds(62)));

        var stored = store.Get(ride.ScheduledRideId)!;
        Assert.Equal(ScheduledRideStatus.Failed, stored.Status);
        Assert.Equal(3, stored.Attempts);
        Assert.Contains("route could not be calculated", stored.LastError ?? string.Empty);
        Assert.Equal(3, creator.Calls);
    }

    [Fact]
    public async Task ValidationFailure_RetriesThenFails()
    {
        var store = new InMemoryScheduledRideStore();
        var ride = DueRide();
        store.Seed(ride);
        var creator = new FakeCreator
        {
            Result = _ => CreateRideResult.Invalid("Payment method is invalid."),
        };
        var dispatcher = Dispatcher(store, creator);

        await dispatcher.DispatchOnceAsync(Now);
        await dispatcher.DispatchOnceAsync(Now.AddSeconds(31));
        await dispatcher.DispatchOnceAsync(Now.AddSeconds(62));

        var stored = store.Get(ride.ScheduledRideId)!;
        Assert.Equal(ScheduledRideStatus.Failed, stored.Status);
        Assert.Equal("Payment method is invalid.", stored.LastError);
    }

    [Fact]
    public async Task CreatorException_IsRetried_WithoutLeakingExceptionText()
    {
        var store = new InMemoryScheduledRideStore();
        var ride = DueRide();
        store.Seed(ride);
        var creator = new FakeCreator
        {
            Result = _ => throw new InvalidOperationException("secret connection string"),
        };
        var dispatcher = Dispatcher(store, creator);

        await dispatcher.DispatchOnceAsync(Now);
        await dispatcher.DispatchOnceAsync(Now.AddSeconds(31));
        await dispatcher.DispatchOnceAsync(Now.AddSeconds(62));

        var stored = store.Get(ride.ScheduledRideId)!;
        Assert.Equal(ScheduledRideStatus.Failed, stored.Status);
        Assert.Equal(ScheduledRideDispatcher.UnexpectedFailureMessage, stored.LastError);
    }

    [Fact]
    public async Task CancelledRide_IsNotClaimed()
    {
        var store = new InMemoryScheduledRideStore();
        var ride = DueRide() with { Status = ScheduledRideStatus.Cancelled };
        store.Seed(ride);
        var creator = new FakeCreator();
        var dispatcher = Dispatcher(store, creator);

        Assert.False(await dispatcher.DispatchOnceAsync(Now));
        Assert.Equal(0, creator.Calls);
    }

    [Fact]
    public async Task NotYetDueRide_IsNotClaimed()
    {
        var store = new InMemoryScheduledRideStore();
        store.Seed(DueRide(scheduledAt: Now.AddMinutes(5)));
        var creator = new FakeCreator();
        var dispatcher = Dispatcher(store, creator);

        Assert.False(await dispatcher.DispatchOnceAsync(Now));
        Assert.Equal(0, creator.Calls);
    }
}
