using Trip.Application;
using Trip.Domain;
using Xunit;

namespace Trip.Tests.Domain;

// Pure proofs for the commercial contract, canonical arrival and tier pricing.
// No DB/web host: these pin domain invariants and deterministic policy.
public sealed class ProductParityDomainTests
{
    private static readonly DateTime At = new(2026, 11, 27, 8, 0, 0, DateTimeKind.Utc);
    private static readonly Guid Reservation = Guid.Parse("dddddddd-dddd-dddd-dddd-dddddddddddd");
    private const string Driver = "driver-parity-001";

    private static global::Trip.Domain.Trip Matching()
    {
        var fare = P0FarePolicy.Freeze(
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652), At);
        return global::Trip.Domain.Trip.Create(
            Guid.NewGuid(), "rider-parity-001",
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652), fare, At);
    }

    private static global::Trip.Domain.Trip Accepted()
    {
        var trip = Matching();
        Assert.True(trip.RecordDriverReservation(Driver, Reservation, 0, At.AddMinutes(1)));
        Assert.True(trip.RecordDriverAccepted(Driver, Reservation, 0, At.AddMinutes(2)));
        return trip;
    }

    [Fact]
    public void Create_DefaultsPreserveLegacyCommercialContract()
    {
        var trip = Matching();

        Assert.Equal(TripServiceTier.Motorbike, trip.ServiceTier);
        Assert.Equal(TripPaymentMethod.Cash, trip.PaymentMethod);
        Assert.Equal("p0-v1", trip.Fare.PriceVersion);
        Assert.Null(trip.ArrivedAt);
        Assert.Null(trip.CompletedAt);
    }

    [Fact]
    public void Create_PersistsExplicitTierAndPaymentMethod()
    {
        var fare = P0FarePolicy.Freeze(
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652), At, TripServiceTier.Car);
        var trip = global::Trip.Domain.Trip.Create(
            Guid.NewGuid(), "rider", new GeoPoint(10.772, 106.698),
            new GeoPoint(10.818, 106.652), fare, At, TripServiceTier.Car, TripPaymentMethod.Wallet);

        Assert.Equal(TripServiceTier.Car, trip.ServiceTier);
        Assert.Equal(TripPaymentMethod.Wallet, trip.PaymentMethod);
        Assert.Equal("p0-v1-car", trip.Fare.PriceVersion);
    }

    [Theory]
    [InlineData("SUV")]
    [InlineData("LARGE-CAR")]
    public void Create_RejectsUnknownTier(string tier)
    {
        Assert.Throws<ArgumentException>(() => global::Trip.Domain.Trip.Create(
            Guid.NewGuid(), "rider", new GeoPoint(10, 106), new GeoPoint(11, 106),
            new FareSnapshot(1000, "VND", "p0-v1", At), At, tier));
    }

    [Fact]
    public void Arrival_IsCurrentAssignmentFenced_AndIdempotent()
    {
        var trip = Accepted();
        var version = trip.Version;

        Assert.True(trip.RecordDriverArrived(Driver, Reservation, 0, At.AddMinutes(3)));
        Assert.Equal(TripState.DriverArrived, trip.State);
        Assert.Equal(At.AddMinutes(3), trip.ArrivedAt);
        Assert.Equal(version + 1, trip.Version);

        Assert.False(trip.RecordDriverArrived(Driver, Reservation, 0, At.AddMinutes(4)));
        Assert.Equal(version + 1, trip.Version);

        Assert.Throws<InvalidOperationException>(() =>
            trip.RecordDriverArrived("foreign", Reservation, 0, At.AddMinutes(4)));
        Assert.Throws<InvalidOperationException>(() =>
            trip.RecordDriverArrived(Driver, Guid.NewGuid(), 0, At.AddMinutes(4)));
        Assert.Equal(TripState.DriverArrived, trip.State);
    }

    [Fact]
    public void Arrival_ThenPayment_ReachesReadyToStart()
    {
        var trip = Accepted();
        Assert.True(trip.RecordDriverArrived(Driver, Reservation, 0, At.AddMinutes(3)));
        Assert.True(trip.MarkPaymentAuthorized(Driver, Reservation, 0, "auth-parity", At.AddMinutes(4)));

        Assert.Equal(TripState.ReadyToStart, trip.State);
        Assert.True(trip.IsPaymentAuthorized);
        Assert.Equal(At.AddMinutes(3), trip.ArrivedAt);
    }

    [Fact]
    public void Arrival_AfterPayment_IsAllowed_AndStartStillRequiresAuthorization()
    {
        var trip = Accepted();
        Assert.True(trip.MarkPaymentAuthorized(Driver, Reservation, 0, "auth-parity", At.AddMinutes(3)));
        Assert.True(trip.RecordDriverArrived(Driver, Reservation, 0, At.AddMinutes(4)));
        Assert.Equal(TripState.DriverArrived, trip.State);

        Assert.True(trip.StartTrip(Driver, Reservation, 0, At.AddMinutes(5)));
        Assert.Equal(TripState.InProgress, trip.State);
        Assert.True(trip.CompleteTrip(Driver, Reservation, 0, At.AddMinutes(6)));
        Assert.Equal(TripState.Completed, trip.State);
        Assert.Equal(At.AddMinutes(6), trip.CompletedAt);
    }

    [Fact]
    public void ArrivedTrip_WithoutPayment_CannotStart()
    {
        var trip = Accepted();
        Assert.True(trip.RecordDriverArrived(Driver, Reservation, 0, At.AddMinutes(3)));

        Assert.Throws<InvalidOperationException>(() =>
            trip.StartTrip(Driver, Reservation, 0, At.AddMinutes(4)));
        Assert.Equal(TripState.DriverArrived, trip.State);
    }

    [Fact]
    public void CompletedTrip_CannotRecordLateArrival()
    {
        var trip = Accepted();
        trip.MarkPaymentAuthorized(Driver, Reservation, 0, "auth", At.AddMinutes(3));
        trip.StartTrip(Driver, Reservation, 0, At.AddMinutes(4));
        trip.CompleteTrip(Driver, Reservation, 0, At.AddMinutes(5));

        Assert.Throws<InvalidOperationException>(() =>
            trip.RecordDriverArrived(Driver, Reservation, 0, At.AddMinutes(6)));
    }

    [Fact]
    public void Rehydrate_PreservesArrivalAndCompletionFacts()
    {
        var trip = global::Trip.Domain.Trip.Rehydrate(
            Guid.NewGuid(), "rider", TripState.Completed, 0, 7,
            new GeoPoint(10, 106), new GeoPoint(11, 106),
            new FareSnapshot(10000, "VND", "p0-v1", At), At, At.AddMinutes(5),
            assignedDriverId: Driver, reservationId: Reservation,
            isPaymentAuthorized: true, paymentOperationKey: "auth",
            serviceTier: TripServiceTier.LargeCar, paymentMethod: TripPaymentMethod.Card,
            arrivedAtUtc: At.AddMinutes(2), completedAtUtc: At.AddMinutes(5));

        Assert.Equal(TripState.Completed, trip.State);
        Assert.Equal(TripServiceTier.LargeCar, trip.ServiceTier);
        Assert.Equal(TripPaymentMethod.Card, trip.PaymentMethod);
        Assert.Equal(At.AddMinutes(2), trip.ArrivedAt);
        Assert.Equal(At.AddMinutes(5), trip.CompletedAt);
        Assert.Equal(7, trip.Version);
    }

    [Fact]
    public void TierPricing_IsDeterministic_AndMotorbikeUnchanged()
    {
        var motorbike = P0FarePolicy.Freeze(
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652), At);
        var car = P0FarePolicy.Freeze(
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652), At, TripServiceTier.Car);
        var large = P0FarePolicy.Freeze(
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652), At, TripServiceTier.LargeCar);

        Assert.Equal(101000, motorbike.AmountMinor);
        Assert.Equal("p0-v1", motorbike.PriceVersion);
        Assert.Equal(152000, car.AmountMinor);
        Assert.Equal("p0-v1-car", car.PriceVersion);
        Assert.Equal(202000, large.AmountMinor);
        Assert.Equal("p0-v1-large-car", large.PriceVersion);
        Assert.True(car.AmountMinor > motorbike.AmountMinor);
        Assert.True(large.AmountMinor > car.AmountMinor);
    }

    [Fact]
    public void QuotePolicy_ReflectsTierAndPayment()
    {
        Assert.True(RideQuotePolicy.TryCreate(
            10.772, 106.698, 10.818, 106.652, At,
            TripServiceTier.Car, TripPaymentMethod.Card,
            out var quote, out var error));
        Assert.Null(error);
        Assert.Equal(TripServiceTier.Car, quote.ServiceTier);
        Assert.Equal(TripPaymentMethod.Card, quote.PaymentMethod);
        Assert.Equal(152000, quote.Fare.AmountMinor);
        Assert.Equal("p0-v1-car", quote.Fare.PriceVersion);

        Assert.False(RideQuotePolicy.TryCreate(
            10.772, 106.698, 10.818, 106.652, At,
            "SUV", TripPaymentMethod.Card, out _, out var tierError));
        Assert.NotNull(tierError);
    }

    [Fact]
    public void Fingerprint_DefaultsKeepLegacyIdentity_AndCommercialInputsChangeIt()
    {
        var legacy = CreateRideFingerprint.Compute(10.772, 106.698, 10.818, 106.652);
        var explicitDefaults = CreateRideFingerprint.Compute(
            10.772, 106.698, 10.818, 106.652,
            TripServiceTier.Motorbike, TripPaymentMethod.Cash);
        var car = CreateRideFingerprint.Compute(
            10.772, 106.698, 10.818, 106.652,
            TripServiceTier.Car, TripPaymentMethod.Cash);
        var card = CreateRideFingerprint.Compute(
            10.772, 106.698, 10.818, 106.652,
            TripServiceTier.Motorbike, TripPaymentMethod.Card);
        var quote = CreateRideFingerprint.Compute(
            10.772, 106.698, 10.818, 106.652,
            TripServiceTier.Motorbike, TripPaymentMethod.Cash, Guid.NewGuid());

        Assert.Equal(legacy, explicitDefaults);
        Assert.NotEqual(legacy, car);
        Assert.NotEqual(legacy, card);
        Assert.NotEqual(legacy, quote);
    }
}
