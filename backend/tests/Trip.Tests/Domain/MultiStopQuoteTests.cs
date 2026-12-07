using Trip.Api;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Domain;

// Multi-stop quote proofs without a database/web host: the deterministic
// straight-line provider prices the full pickup -> stop -> dropoff chain, the
// quote row keeps the ordered stops, and redemption rejects a different list.
public sealed class MultiStopQuoteTests
{
    private const string Rider = "rider-multi-stop";
    private static readonly GeoPoint Stop = new(10.800, 106.680);
    private static readonly GeoPoint OtherStop = new(10.790, 106.670);

    private static RideQuote NewQuote(IReadOnlyList<GeoPoint> stops)
    {
        Assert.True(RideQuotePolicy.TryCreate(
            PricingTestData.Pickup.Latitude, PricingTestData.Pickup.Longitude,
            PricingTestData.Dropoff.Latitude, PricingTestData.Dropoff.Longitude,
            PricingTestData.At, TripServiceTier.Motorbike, TripPaymentMethod.Cash,
            out var quote, out var error, stops));
        Assert.Null(error);
        return quote;
    }

    private static TripQuote CreateQuoteRow(IReadOnlyList<GeoPoint> stops)
    {
        var quote = NewQuote(stops);
        return TripQuote.Create(
            quote, Rider, PricingTestData.Pickup, PricingTestData.Dropoff,
            TripServiceTier.Motorbike, TripPaymentMethod.Cash, quote.Fare.FrozenAt);
    }

    [Fact]
    public void Quote_StoresOrderedStops_AndPricesEveryLeg()
    {
        var quote = NewQuote([Stop]);
        var direct = GeoMath.HaversineMeters(
            PricingTestData.Pickup.Latitude, PricingTestData.Pickup.Longitude,
            PricingTestData.Dropoff.Latitude, PricingTestData.Dropoff.Longitude);
        var full = GeoMath.HaversineMeters(
                PricingTestData.Pickup.Latitude, PricingTestData.Pickup.Longitude,
                Stop.Latitude, Stop.Longitude) +
            GeoMath.HaversineMeters(
                Stop.Latitude, Stop.Longitude,
                PricingTestData.Dropoff.Latitude, PricingTestData.Dropoff.Longitude);

        Assert.Single(quote.Stops);
        Assert.Equal(Stop, quote.Stops[0]);
        Assert.Equal(full, quote.DistanceKm * 1000.0, 3);
        Assert.True(quote.DistanceKm * 1000.0 > direct);

        var row = TripQuote.Create(
            quote, Rider, PricingTestData.Pickup, PricingTestData.Dropoff,
            TripServiceTier.Motorbike, TripPaymentMethod.Cash, quote.Fare.FrozenAt);

        Assert.NotNull(row.Stops);
        var stored = row.ResolveStops();
        Assert.Single(stored);
        Assert.Equal(Stop, stored[0]);
        Assert.NotEqual(
            RouteMetrics.ComputeRouteHash(
                PricingTestData.Pickup, PricingTestData.Dropoff,
                TripServiceTier.Motorbike, full, RouteMetrics.SourceStraightLine),
            quote.RouteHash);
    }

    [Fact]
    public void TripSnapshot_ReturnsStopsInCanonicalOrder()
    {
        var quote = CreateQuoteRow([Stop]);
        var trip = global::Trip.Domain.Trip.Create(
            Guid.NewGuid(), Rider, PricingTestData.Pickup, PricingTestData.Dropoff,
            quote.ToFareSnapshot(), PricingTestData.At,
            stops: quote.ResolveStops());

        var snapshot = TripSnapshotDto.FromDomain(trip);

        Assert.NotNull(snapshot.Stops);
        Assert.Single(snapshot.Stops!);
        Assert.Equal(Stop.Latitude, snapshot.Stops![0].Latitude);
        Assert.Equal(Stop.Longitude, snapshot.Stops![0].Longitude);
    }

    [Fact]
    public async Task Redemption_RejectsDifferentOrMissingStops()
    {
        var quote = CreateQuoteRow([Stop]);
        var route = await new StraightLineRouteMetricsProvider(PricingTestData.Options())
            .GetAsync(
                PricingTestData.Pickup, PricingTestData.Dropoff,
                TripServiceTier.Motorbike, stops: quote.ResolveStops());

        Assert.True(QuoteLockPolicy.TryValidate(
            quote, Rider, PricingTestData.Pickup, PricingTestData.Dropoff,
            TripServiceTier.Motorbike, TripPaymentMethod.Cash, null, route.Metrics!,
            PricingTestData.At.AddMinutes(1), quote.FarePriceVersion,
            out _, out _, stops: quote.ResolveStops()));

        Assert.False(QuoteLockPolicy.TryValidate(
            quote, Rider, PricingTestData.Pickup, PricingTestData.Dropoff,
            TripServiceTier.Motorbike, TripPaymentMethod.Cash, null, route.Metrics!,
            PricingTestData.At.AddMinutes(1), quote.FarePriceVersion,
            out var wrongCode, out _, stops: [OtherStop]));
        Assert.Equal(QuoteLockPolicy.QuoteInvalid, wrongCode);

        Assert.False(QuoteLockPolicy.TryValidate(
            quote, Rider, PricingTestData.Pickup, PricingTestData.Dropoff,
            TripServiceTier.Motorbike, TripPaymentMethod.Cash, null, route.Metrics!,
            PricingTestData.At.AddMinutes(1), quote.FarePriceVersion,
            out var missingCode, out _, stops: null));
        Assert.Equal(QuoteLockPolicy.QuoteInvalid, missingCode);
    }
}
