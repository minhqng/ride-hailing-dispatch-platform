using Microsoft.Extensions.Configuration;
using Trip.Application;

namespace Trip.Tests.Domain;

public sealed class DriverOfferPolicyTests
{
    private static Guid Id() => Guid.NewGuid();

    [Fact]
    public void Exact_driver_reservation_and_trip_projection_is_current_before_deadline()
    {
        var tripId = Id();
        var reservationId = Id();
        var reservedAt = new DateTime(2026, 11, 26, 10, 0, 0, DateTimeKind.Utc);
        var policy = new DriverOfferPolicy(30);
        var expiresAt = policy.ExpiresAt(reservedAt);

        Assert.Equal(DriverOfferProjectionState.Current, DriverOfferProjection.Evaluate(
            "driver-a", "RESERVED", tripId, reservationId, 3, tripId, "driver-a",
            "DRIVER_RESERVED", "driver-a", reservationId, 3,
            reservedAt.AddSeconds(29), expiresAt));
    }

    [Fact]
    public void Deadline_is_server_owned_and_inclusive()
    {
        var policy = new DriverOfferPolicy(30);
        var reservedAt = new DateTime(2026, 11, 26, 10, 0, 0, DateTimeKind.Utc);
        var expiresAt = policy.ExpiresAt(reservedAt);

        var tripId = Id();
        var reservationId = Id();
        Assert.False(policy.IsExpired(reservedAt.AddSeconds(29.999), expiresAt));
        Assert.True(policy.IsExpired(reservedAt.AddSeconds(30), expiresAt));
        Assert.Equal(DriverOfferProjectionState.Expired, DriverOfferProjection.Evaluate(
            "driver-a", "RESERVED", tripId, reservationId, 3, tripId, "driver-a",
            "DRIVER_RESERVED", "driver-a", reservationId, 3,
            reservedAt.AddSeconds(30), expiresAt));
    }

    [Fact]
    public void Stale_foreign_or_accepting_assignment_is_never_a_current_offer()
    {
        var tripId = Id();
        var reservationId = Id();
        var expiresAt = DateTime.UtcNow.AddSeconds(30);

        Assert.Equal(DriverOfferProjectionState.None, DriverOfferProjection.Evaluate(
            "driver-a", "RESERVED", tripId, reservationId, 3, tripId, "driver-a",
            "DRIVER_ACCEPTED", "driver-a", reservationId, 3, DateTime.UtcNow, expiresAt));
        Assert.Equal(DriverOfferProjectionState.None, DriverOfferProjection.Evaluate(
            "driver-a", "RESERVED", tripId, reservationId, 3, tripId, "driver-a",
            "DRIVER_RESERVED", "driver-a", Id(), 3, DateTime.UtcNow, expiresAt));
        Assert.Equal(DriverOfferProjectionState.None, DriverOfferProjection.Evaluate(
            "driver-a", "RESERVED", tripId, reservationId, 3, tripId, "driver-a",
            "DRIVER_RESERVED", "driver-b", reservationId, 3, DateTime.UtcNow, expiresAt));
        Assert.Equal(DriverOfferProjectionState.None, DriverOfferProjection.Evaluate(
            "driver-a", "ON_TRIP", tripId, reservationId, 3, tripId, "driver-a",
            "DRIVER_RESERVED", "driver-a", reservationId, 3, DateTime.UtcNow, expiresAt));
    }

    [Fact]
    public void Correlation_is_stable_per_reservation_and_distinct_across_reservations()
    {
        var first = Id();
        var second = Id();
        Assert.Equal(DriverOfferPolicy.CorrelationId(first), DriverOfferPolicy.CorrelationId(first));
        Assert.NotEqual(DriverOfferPolicy.CorrelationId(first), DriverOfferPolicy.CorrelationId(second));
        Assert.StartsWith("offer:", DriverOfferPolicy.CorrelationId(first));
    }

    [Fact]
    public void Configuration_is_bounded_and_invalid_values_fail_startup()
    {
        static DriverOfferPolicy Read(string? value) => DriverOfferPolicy.FromConfiguration(
            new ConfigurationBuilder().AddInMemoryCollection(new Dictionary<string, string?>
            {
                ["DriverOffer:TtlSeconds"] = value
            }).Build());

        Assert.Equal(30, Read(null).TtlSeconds);
        Assert.Equal(1, Read("1").TtlSeconds);
        Assert.Equal(45, Read("45").TtlSeconds);
        Assert.Equal(300, Read("300").TtlSeconds);
        Assert.Throws<InvalidOperationException>(() => Read("0"));
        Assert.Throws<InvalidOperationException>(() => Read("301"));
        Assert.Throws<InvalidOperationException>(() => Read("not-a-number"));
    }
}
