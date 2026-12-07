using Microsoft.EntityFrameworkCore;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Domain;

// No database required: proves the pricing migration is discovered by EF and
// the runtime model contains the new mapped properties.
public sealed class PricingMigrationModelTests
{
    [Fact]
    public void Migration_IsDiscovered()
    {
        var options = new DbContextOptionsBuilder<TripDbContext>()
            .UseNpgsql("Host=localhost;Database=unused;Username=unused;Password=unused")
            .Options;
        using var db = new TripDbContext(options);

        Assert.Contains(db.Database.GetMigrations(), m => m.Contains("AddPricingEngine"));
        Assert.Contains(db.Database.GetMigrations(), m => m.Contains("AddMembership"));
        Assert.Contains(db.Database.GetMigrations(), m => m.Contains("AddRideStops"));
    }

    [Fact]
    public void RuntimeModel_MapsStopsAsJsonb()
    {
        var options = new DbContextOptionsBuilder<TripDbContext>()
            .UseNpgsql("Host=localhost;Database=unused;Username=unused;Password=unused")
            .Options;
        using var db = new TripDbContext(options);

        var trip = db.Model.FindEntityType(typeof(TripRecord))!;
        var tripStops = trip.FindProperty(nameof(TripRecord.Stops))!;
        Assert.Equal("stops", tripStops.GetColumnName());
        Assert.Equal("jsonb", tripStops.GetColumnType());

        var quote = db.Model.FindEntityType(typeof(TripQuote))!;
        var quoteStops = quote.FindProperty(nameof(TripQuote.Stops))!;
        Assert.Equal("jsonb", quoteStops.GetColumnType());
    }

    [Fact]
    public void RuntimeModel_UsesPricingColumns()
    {
        var options = new DbContextOptionsBuilder<TripDbContext>()
            .UseNpgsql("Host=localhost;Database=unused;Username=unused;Password=unused")
            .Options;
        using var db = new TripDbContext(options);

        var trip = db.Model.FindEntityType(typeof(TripRecord))!;
        Assert.Equal("fare_base_minor", trip.FindProperty(nameof(TripRecord.FareBaseMinor))!.GetColumnName());
        Assert.Equal("promo_code", trip.FindProperty(nameof(TripRecord.PromoCode))!.GetColumnName());
        Assert.Equal("fare_driver_net_minor",
            trip.FindProperty(nameof(TripRecord.FareDriverNetMinor))!.GetColumnName());

        var quote = db.Model.FindEntityType(typeof(TripQuote))!;
        Assert.Equal("DistanceSource",
            quote.FindProperty(nameof(TripQuote.DistanceSource))!.GetColumnName());
        Assert.Equal("RouteHash", quote.FindProperty(nameof(TripQuote.RouteHash))!.GetColumnName());
        Assert.Equal("MembershipTier",
            quote.FindProperty(nameof(TripQuote.MembershipTier))!.GetColumnName());

        var membership = db.Model.FindEntityType(typeof(RiderMembership))!;
        Assert.Equal("rider_memberships", membership.GetTableName());
        Assert.Equal("Tier", membership.FindProperty(nameof(RiderMembership.Tier))!.GetColumnName());
    }
}
