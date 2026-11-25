using Trip.Domain;

namespace Trip.Tests.TrustClosure;

// Shared pure fixture for C-W13 mobile resilience proofs. It drives the real
// Trip aggregate through the public lifecycle; no test-only transition hook is
// used, so the completed physical ride is the same state production commits.
internal static class CompletedTripFixture
{
    internal const string DriverId = "driver-c-w13-001";
    internal const int Round = 0;
    internal static readonly Guid ReservationId = Guid.Parse("cccccccc-cccc-cccc-cccc-cccccccccccc");
    internal static readonly DateTime At = new(2026, 11, 25, 8, 0, 0, DateTimeKind.Utc);

    internal static global::Trip.Domain.Trip Build()
    {
        var trip = global::Trip.Domain.Trip.Create(
            Guid.NewGuid(), "rider-c-w13-001",
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "p0-v1", At), At);

        Assert.True(trip.RecordDriverReservation(DriverId, ReservationId, Round, At.AddMinutes(1)));
        Assert.True(trip.RecordDriverAccepted(DriverId, ReservationId, Round, At.AddMinutes(2)));
        Assert.True(trip.MarkPaymentAuthorized(DriverId, ReservationId, Round, "auth-c-w13", At.AddMinutes(3)));
        Assert.True(trip.StartTrip(DriverId, ReservationId, Round, At.AddMinutes(4)));
        Assert.True(trip.CompleteTrip(DriverId, ReservationId, Round, At.AddMinutes(5)));
        return trip;
    }
}
