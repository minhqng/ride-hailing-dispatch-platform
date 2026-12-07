using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Trip.Application;
using Trip.Domain;
using Trip.Domain.Membership;
using Trip.Domain.Pricing;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Integration;

// HTTP + PostgreSQL proofs for the product-parity surface: commercial create,
// quote redemption, arrival-snapshot fields, rating, receipt, history and
// driver earnings. Test auth is the existing test-only header scheme.
[Collection(TripDatabaseCollection.Name)]
public sealed class ProductParityApiTests : IClassFixture<TripApiFactory>
{
    private readonly TripPostgresFixture _db;
    private readonly TripApiFactory _factory;

    public ProductParityApiTests(TripPostgresFixture db, TripApiFactory factory)
    {
        _db = db;
        _factory = factory;
    }

    private DbContextOptions<TripDbContext> Options =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(_db.ConnectionString).Options;

    private static string Rider() => "rider-parity-" + Guid.NewGuid().ToString("N");
    private static string Driver() => "driver-parity-" + Guid.NewGuid().ToString("N");
    private static string Key() => "key-parity-" + Guid.NewGuid().ToString("N");

    private HttpClient Client(string subject, string? role = "Rider")
    {
        var client = _factory.CreateClientWithDatabase(_db.ConnectionString);
        client.DefaultRequestHeaders.Add("X-Test-Sub", subject);
        if (role is not null) client.DefaultRequestHeaders.Add("X-Test-Role", role);
        return client;
    }

    private static HttpRequestMessage PostRide(
        double pickupLat, double pickupLon, double dropoffLat, double dropoffLon,
        string key, string? tier = null, string? payment = null, Guid? quoteId = null)
    {
        object body = new
        {
            pickup = new { latitude = pickupLat, longitude = pickupLon },
            dropoff = new { latitude = dropoffLat, longitude = dropoffLon },
            serviceTier = tier,
            paymentMethod = payment,
            quoteId,
        };
        return new HttpRequestMessage(HttpMethod.Post, "/rides")
        {
            Headers = { { "Idempotency-Key", key } },
            Content = JsonContent.Create(body),
        };
    }

    private async Task<global::Trip.Domain.Trip> SeedCompletedAsync(
        string rider, string driver, DateTime at,
        string tier = TripServiceTier.Motorbike,
        string payment = TripPaymentMethod.Cash,
        int stars = 0, long tipMinor = 0,
        FareSnapshot? fare = null)
    {
        var pickup = new GeoPoint(10.772, 106.698);
        var dropoff = new GeoPoint(10.818, 106.652);
        var trip = global::Trip.Domain.Trip.Create(
            Guid.NewGuid(), rider, pickup, dropoff,
            fare ?? PricingTestData.Fare(tier, at), at, tier, payment);
        var reservation = Guid.NewGuid();
        Assert.True(trip.RecordDriverReservation(driver, reservation, 0, at.AddMinutes(1)));
        Assert.True(trip.RecordDriverAccepted(driver, reservation, 0, at.AddMinutes(2)));
        Assert.True(trip.RecordDriverArrived(driver, reservation, 0, at.AddMinutes(3)));
        Assert.True(trip.MarkPaymentAuthorized(driver, reservation, 0, "auth-" + trip.TripId, at.AddMinutes(4)));
        Assert.True(trip.StartTrip(driver, reservation, 0, at.AddMinutes(5)));
        Assert.True(trip.CompleteTrip(driver, reservation, 0, at.AddMinutes(6)));

        await using var db = new TripDbContext(Options);
        await new TripRepository(db).AddAsync(trip);
        if (stars > 0)
        {
            db.Ratings.Add(TripRating.Create(
                trip.TripId, rider, driver, stars, tipMinor, at.AddMinutes(7)));
            await db.SaveChangesAsync();
        }

        return trip;
    }

    private async Task<global::Trip.Domain.Trip> SeedMatchingAsync(string rider, DateTime at)
    {
        var pickup = new GeoPoint(10.772, 106.698);
        var dropoff = new GeoPoint(10.818, 106.652);
        var trip = global::Trip.Domain.Trip.Create(
            Guid.NewGuid(), rider, pickup, dropoff,
            PricingTestData.Fare(TripServiceTier.Motorbike, at), at);
        await using var db = new TripDbContext(Options);
        await new TripRepository(db).AddAsync(trip);
        return trip;
    }

    private static async Task<JsonElement> BodyAsync(HttpResponseMessage response)
    {
        var text = await response.Content.ReadAsStringAsync();
        return JsonDocument.Parse(text).RootElement;
    }

    private static string Str(JsonElement el, string name) =>
        el.TryGetProperty(name, out var v) ? v.GetString() ?? string.Empty : string.Empty;

    [Fact]
    public async Task CreateRide_AcceptsCommercialContract_AndReplaysIdempotently()
    {
        var rider = Rider();
        using var client = Client(rider);
        var key = Key();

        using var created = await client.SendAsync(
            PostRide(10.772, 106.698, 10.818, 106.652, key, TripServiceTier.Car, TripPaymentMethod.Card));
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var body = await BodyAsync(created);
        Assert.Equal("CAR", Str(body, "serviceTier"));
        Assert.Equal("CARD", Str(body, "paymentMethod"));
        Assert.Equal("p1-v1", body.GetProperty("fare").GetProperty("priceVersion").GetString());
        Assert.Equal(131153, body.GetProperty("fare").GetProperty("amountMinor").GetInt64());
        var createPricing = body.GetProperty("pricing");
        Assert.Equal(25_000, createPricing.GetProperty("baseMinor").GetInt64());
        Assert.Equal(131_153, createPricing.GetProperty("totalMinor").GetInt64());
        Assert.Equal("STRAIGHT_LINE", createPricing.GetProperty("distanceSource").GetString());
        var tripId = Str(body, "tripId");

        using var replay = await client.SendAsync(
            PostRide(10.772, 106.698, 10.818, 106.652, key, TripServiceTier.Car, TripPaymentMethod.Card));
        Assert.Equal(HttpStatusCode.OK, replay.StatusCode);
        Assert.Equal(tripId, Str(await BodyAsync(replay), "tripId"));

        using var conflict = await client.SendAsync(
            PostRide(10.772, 106.698, 10.818, 106.652, key, TripServiceTier.LargeCar, TripPaymentMethod.Card));
        Assert.Equal(HttpStatusCode.Conflict, conflict.StatusCode);
        Assert.Equal("IDEMPOTENCY_CONFLICT", Str(await BodyAsync(conflict), "code"));
    }

    [Fact]
    public async Task CreateRide_RejectsUnknownTierWithEnvelope()
    {
        using var client = Client(Rider());
        using var response = await client.SendAsync(
            PostRide(10.772, 106.698, 10.818, 106.652, Key(), "SUV", TripPaymentMethod.Cash));

        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        var body = await BodyAsync(response);
        Assert.Equal("VALIDATION_FAILED", Str(body, "code"));
        Assert.Equal("DO_NOT_RETRY", Str(body, "retryDirective"));
    }

    [Fact]
    public async Task Quote_Redemption_FreezesServerFare_AndRejectsMismatchAndExpiry()
    {
        var rider = Rider();
        using var client = Client(rider);

        using var quoteResponse = await client.PostAsJsonAsync("/quotes", new
        {
            pickup = new { latitude = 10.772, longitude = 106.698 },
            dropoff = new { latitude = 10.818, longitude = 106.652 },
            serviceTier = TripServiceTier.Car,
            paymentMethod = TripPaymentMethod.Card,
        });
        Assert.Equal(HttpStatusCode.OK, quoteResponse.StatusCode);
        var quote = await BodyAsync(quoteResponse);
        var quoteId = Guid.Parse(Str(quote, "quoteId"));
        var quotedFare = quote.GetProperty("fare").GetProperty("amountMinor").GetInt64();
        var createKey = Key();

        using var created = await client.SendAsync(PostRide(
            10.772, 106.698, 10.818, 106.652, createKey,
            TripServiceTier.Car, TripPaymentMethod.Card, quoteId));
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var createdBody = await BodyAsync(created);
        var createdTripId = Str(createdBody, "tripId");
        Assert.Equal(quotedFare, createdBody.GetProperty("fare").GetProperty("amountMinor").GetInt64());

        // A retried committed create replays even if the quote has since
        // expired: the idempotency claim is resolved before quote checks.
        await using (var db = new TripDbContext(Options))
        {
            await db.Database.ExecuteSqlInterpolatedAsync(
                $"UPDATE trip_quotes SET \"ExpiresAt\" = {DateTime.UtcNow.AddMinutes(-1)} WHERE \"QuoteId\" = {quoteId}");
        }
        using var replay = await client.SendAsync(PostRide(
            10.772, 106.698, 10.818, 106.652, createKey,
            TripServiceTier.Car, TripPaymentMethod.Card, quoteId));
        Assert.Equal(HttpStatusCode.OK, replay.StatusCode);
        Assert.Equal(createdTripId, Str(await BodyAsync(replay), "tripId"));

        // A different destination with the same quote is a mismatch. Use a
        // fresh Rider so the previous active Trip does not win first.
        var mismatchRider = Rider();
        using var mismatchClient = Client(mismatchRider);
        using var mismatchQuoteResponse = await mismatchClient.PostAsJsonAsync("/quotes", new
        {
            pickup = new { latitude = 10.772, longitude = 106.698 },
            dropoff = new { latitude = 10.818, longitude = 106.652 },
            serviceTier = TripServiceTier.Car,
            paymentMethod = TripPaymentMethod.Card,
        });
        var mismatchQuote = await BodyAsync(mismatchQuoteResponse);
        var mismatchQuoteId = Guid.Parse(Str(mismatchQuote, "quoteId"));
        using var mismatch = await mismatchClient.SendAsync(PostRide(
            10.772, 106.698, 11.000, 106.700, Key(),
            TripServiceTier.Car, TripPaymentMethod.Card, mismatchQuoteId));
        Assert.Equal(HttpStatusCode.BadRequest, mismatch.StatusCode);
        var mismatchBody = await BodyAsync(mismatch);
        Assert.Equal("QUOTE_INVALID", Str(mismatchBody, "code"));

        // A tampered stored amount is not redeemable as a frozen price.
        var tamperRider = Rider();
        using var tamperClient = Client(tamperRider);
        using var tamperQuoteResponse = await tamperClient.PostAsJsonAsync("/quotes", new
        {
            pickup = new { latitude = 10.772, longitude = 106.698 },
            dropoff = new { latitude = 10.818, longitude = 106.652 },
            serviceTier = TripServiceTier.Car,
            paymentMethod = TripPaymentMethod.Card,
        });
        var tamperQuoteId = Guid.Parse(Str(await BodyAsync(tamperQuoteResponse), "quoteId"));
        await using (var db = new TripDbContext(Options))
        {
            await db.Database.ExecuteSqlInterpolatedAsync(
                $"UPDATE trip_quotes SET \"FareAmountMinor\" = 1 WHERE \"QuoteId\" = {tamperQuoteId}");
        }
        using var tampered = await tamperClient.SendAsync(PostRide(
            10.772, 106.698, 10.818, 106.652, Key(),
            TripServiceTier.Car, TripPaymentMethod.Card, tamperQuoteId));
        Assert.Equal(HttpStatusCode.BadRequest, tampered.StatusCode);
        Assert.Equal("QUOTE_INVALID", Str(await BodyAsync(tampered), "code"));

        // Expired quote evidence is rejected before any write.
        var expiredRider = Rider();
        using var expiredClient = Client(expiredRider);
        var expiredId = Guid.NewGuid();
        await using (var db = new TripDbContext(Options))
        {
            db.Quotes.Add(TripQuote.Create(
                expiredId, expiredRider, 10.772, 106.698, 10.818, 106.652,
                TripServiceTier.Car, TripPaymentMethod.Card, 131153, "VND", "p1-v1",
                7.2, 18, DateTime.UtcNow.AddMinutes(-10), DateTime.UtcNow.AddMinutes(-5)));
            await db.SaveChangesAsync();
        }

        using var expired = await expiredClient.SendAsync(PostRide(
            10.772, 106.698, 10.818, 106.652, Key(),
            TripServiceTier.Car, TripPaymentMethod.Card, expiredId));
        Assert.Equal(HttpStatusCode.BadRequest, expired.StatusCode);
        Assert.Equal("QUOTE_EXPIRED", Str(await BodyAsync(expired), "code"));
    }

    [Fact]
    public async Task Rating_IsCompletedOwnedAndOncePerTrip()
    {
        var rider = Rider();
        var driver = Driver();
        var completed = await SeedCompletedAsync(rider, driver, DateTime.UtcNow.AddHours(-2));
        var active = await SeedMatchingAsync(rider, DateTime.UtcNow.AddHours(-1));
        using var client = Client(rider);

        using var rated = await client.PostAsJsonAsync(
            $"/rides/{completed.TripId}/rating", new { stars = 5, tipMinor = 20000 });
        Assert.Equal(HttpStatusCode.Created, rated.StatusCode);
        var ratedBody = await BodyAsync(rated);
        Assert.Equal(5, ratedBody.GetProperty("stars").GetInt32());
        Assert.Equal(20000, ratedBody.GetProperty("tipMinor").GetInt64());
        Assert.Equal(driver, Str(ratedBody, "driverId"));

        using var replay = await client.PostAsJsonAsync(
            $"/rides/{completed.TripId}/rating", new { stars = 5, tipMinor = 20000 });
        Assert.Equal(HttpStatusCode.OK, replay.StatusCode);

        using var changed = await client.PostAsJsonAsync(
            $"/rides/{completed.TripId}/rating", new { stars = 3 });
        Assert.Equal(HttpStatusCode.Conflict, changed.StatusCode);
        Assert.Equal("RATING_CONFLICT", Str(await BodyAsync(changed), "code"));

        using var notCompleted = await client.PostAsJsonAsync(
            $"/rides/{active.TripId}/rating", new { stars = 5 });
        Assert.Equal(HttpStatusCode.Conflict, notCompleted.StatusCode);
        Assert.Equal("RATING_NOT_ALLOWED", Str(await BodyAsync(notCompleted), "code"));

        using var foreign = Client(Rider());
        using var denied = await foreign.PostAsJsonAsync(
            $"/rides/{completed.TripId}/rating", new { stars = 5 });
        Assert.Equal(HttpStatusCode.NotFound, denied.StatusCode);

        using var driverClient = Client(driver, "Driver");
        using var summary = await driverClient.GetAsync("/driver/ratings/summary");
        Assert.Equal(HttpStatusCode.OK, summary.StatusCode);
        var summaryBody = await BodyAsync(summary);
        Assert.Equal(1, summaryBody.GetProperty("ratingCount").GetInt32());
        Assert.Equal(5, summaryBody.GetProperty("averageStars").GetDouble());
        Assert.Equal(20000, summaryBody.GetProperty("tipTotalMinor").GetInt64());
    }

    [Fact]
    public async Task Receipt_IsTerminalOwnedAndLeaksNoInternalKeys()
    {
        var rider = Rider();
        var driver = Driver();
        var completed = await SeedCompletedAsync(
            rider, driver, DateTime.UtcNow.AddHours(-3),
            TripServiceTier.Car, TripPaymentMethod.Card, stars: 4, tipMinor: 15000);
        var active = await SeedMatchingAsync(rider, DateTime.UtcNow.AddHours(-1));
        using var client = Client(rider);

        using var receipt = await client.GetAsync($"/rides/{completed.TripId}/receipt");
        Assert.Equal(HttpStatusCode.OK, receipt.StatusCode);
        var text = await receipt.Content.ReadAsStringAsync();
        var body = JsonDocument.Parse(text).RootElement;
        Assert.Equal("COMPLETED", Str(body, "state"));
        Assert.Equal("CAR", Str(body, "serviceTier"));
        Assert.Equal("CARD", Str(body, "paymentMethod"));
        Assert.Equal(driver, Str(body, "driverId"));
        Assert.Equal(131153, body.GetProperty("fare").GetProperty("fareMinor").GetInt64());
        Assert.Equal(15000, body.GetProperty("fare").GetProperty("tipMinor").GetInt64());
        Assert.Equal(146153, body.GetProperty("fare").GetProperty("totalMinor").GetInt64());
        Assert.Equal(9715, body.GetProperty("fare").GetProperty("taxMinor").GetInt64());
        Assert.Equal(24288, body.GetProperty("fare").GetProperty("commissionMinor").GetInt64());
        Assert.Equal(97150, body.GetProperty("fare").GetProperty("driverNetMinor").GetInt64());
        Assert.Equal("p1-v1",
            body.GetProperty("fare").GetProperty("pricing").GetProperty("priceVersion").GetString());
        Assert.Equal("AUTHORIZED", body.GetProperty("payment").GetProperty("status").GetString());
        Assert.True(body.GetProperty("distanceKm").GetDouble() > 0);
        Assert.True(body.TryGetProperty("completedAt", out var completedAt) &&
            completedAt.ValueKind == JsonValueKind.String);
        Assert.DoesNotContain("paymentOperationKey", text, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("reservationId", text, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("idempotency", text, StringComparison.OrdinalIgnoreCase);

        using var activeReceipt = await client.GetAsync($"/rides/{active.TripId}/receipt");
        Assert.Equal(HttpStatusCode.Conflict, activeReceipt.StatusCode);
        Assert.Equal("RECEIPT_NOT_AVAILABLE", Str(await BodyAsync(activeReceipt), "code"));

        using var foreign = Client(Rider());
        using var denied = await foreign.GetAsync($"/rides/{completed.TripId}/receipt");
        Assert.Equal(HttpStatusCode.NotFound, denied.StatusCode);

        // Cancelled is terminal and still readable, with no charged amount.
        var cancelRider = Rider();
        using var cancelClient = Client(cancelRider);
        using var pending = await cancelClient.SendAsync(
            PostRide(10.772, 106.698, 10.818, 106.652, Key()));
        var pendingId = Str(await BodyAsync(pending), "tripId");
        using var cancelled = await cancelClient.PostAsJsonAsync(
            $"/rides/{pendingId}/cancel", new { expectedVersion = 1 });
        Assert.Equal(HttpStatusCode.OK, cancelled.StatusCode);
        using var cancelledReceipt = await cancelClient.GetAsync($"/rides/{pendingId}/receipt");
        Assert.Equal(HttpStatusCode.OK, cancelledReceipt.StatusCode);
        var cancelledBody = await BodyAsync(cancelledReceipt);
        Assert.Equal("CANCELLED", Str(cancelledBody, "state"));
        Assert.Equal(0, cancelledBody.GetProperty("fare").GetProperty("chargedMinor").GetInt64());
    }

    [Fact]
    public async Task History_IsStablePaginatedAndRiderScoped()
    {
        var rider = Rider();
        var foreignRider = Rider();
        var now = DateTime.UtcNow;
        var oldest = await SeedCompletedAsync(rider, Driver(), now.AddHours(-4));
        var middle = await SeedCompletedAsync(rider, Driver(), now.AddHours(-3));
        var newest = await SeedCompletedAsync(rider, Driver(), now.AddHours(-2));
        var active = await SeedMatchingAsync(rider, now.AddHours(-1));
        var foreign = await SeedCompletedAsync(foreignRider, Driver(), now.AddHours(-1));
        using var client = Client(rider);

        using var first = await client.GetAsync("/rides?limit=2");
        Assert.Equal(HttpStatusCode.OK, first.StatusCode);
        var firstBody = await BodyAsync(first);
        var firstItems = firstBody.GetProperty("items").EnumerateArray().ToList();
        Assert.Equal(2, firstItems.Count);
        Assert.Equal(active.TripId.ToString(), Str(firstItems[0], "tripId"));
        Assert.Equal(newest.TripId.ToString(), Str(firstItems[1], "tripId"));
        var cursor = Str(firstBody, "nextCursor");
        Assert.False(string.IsNullOrWhiteSpace(cursor));

        using var second = await client.GetAsync($"/rides?limit=2&cursor={Uri.EscapeDataString(cursor)}");
        Assert.Equal(HttpStatusCode.OK, second.StatusCode);
        var secondBody = await BodyAsync(second);
        var secondItems = secondBody.GetProperty("items").EnumerateArray().ToList();
        Assert.Equal(2, secondItems.Count);
        Assert.Equal(middle.TripId.ToString(), Str(secondItems[0], "tripId"));
        Assert.Equal(oldest.TripId.ToString(), Str(secondItems[1], "tripId"));

        var allIds = firstItems.Concat(secondItems).Select(x => Str(x, "tripId")).ToList();
        Assert.DoesNotContain(foreign.TripId.ToString(), allIds);
        Assert.Equal(4, allIds.Distinct().Count());

        using var invalidLimit = await client.GetAsync("/rides?limit=101");
        Assert.Equal(HttpStatusCode.BadRequest, invalidLimit.StatusCode);
        using var invalidCursor = await client.GetAsync("/rides?cursor=not-a-cursor");
        Assert.Equal(HttpStatusCode.BadRequest, invalidCursor.StatusCode);
    }

    [Fact]
    public async Task DriverEarnings_DeriveFromOwnedCompletedTripsAndTips()
    {
        var driver = Driver();
        var now = DateTime.UtcNow;
        var first = await SeedCompletedAsync(Rider(), driver, now.AddDays(-2),
            TripServiceTier.Motorbike, TripPaymentMethod.Cash, stars: 5, tipMinor: 10000);
        var second = await SeedCompletedAsync(Rider(), driver, now.AddDays(-1),
            TripServiceTier.Car, TripPaymentMethod.Card, stars: 4, tipMinor: 5000);
        await SeedCompletedAsync(Rider(), Driver(), now.AddDays(-1));

        using var client = Client(driver, "Driver");
        using var summary = await client.GetAsync("/driver/earnings/summary?days=30");
        Assert.Equal(HttpStatusCode.OK, summary.StatusCode);
        var body = await BodyAsync(summary);
        Assert.Equal(2, body.GetProperty("completedTrips").GetInt32());
        Assert.Equal(first.Fare.AmountMinor + second.Fare.AmountMinor,
            body.GetProperty("grossFareMinor").GetInt64());
        Assert.Equal(15000, body.GetProperty("tipsMinor").GetInt64());
        Assert.Equal(first.Fare.AmountMinor + second.Fare.AmountMinor + 15000,
            body.GetProperty("totalMinor").GetInt64());
        Assert.Equal(first.Fare.DriverNetMinor + second.Fare.DriverNetMinor,
            body.GetProperty("driverNetMinor").GetInt64());
        Assert.Equal(first.Fare.DriverNetMinor + second.Fare.DriverNetMinor + 15000,
            body.GetProperty("netTotalMinor").GetInt64());
        Assert.Equal(2, body.GetProperty("byServiceTier").GetArrayLength());

        using var daily = await client.GetAsync("/driver/earnings/daily?days=30");
        Assert.Equal(HttpStatusCode.OK, daily.StatusCode);
        var dailyBody = await BodyAsync(daily);
        Assert.Equal(2, dailyBody.GetProperty("days").GetArrayLength());

        using var invalid = await client.GetAsync("/driver/earnings/summary?days=0");
        Assert.Equal(HttpStatusCode.BadRequest, invalid.StatusCode);
        using var riderRole = Client(driver);
        using var denied = await riderRole.GetAsync("/driver/earnings/summary");
        Assert.Equal(HttpStatusCode.Forbidden, denied.StatusCode);
    }

    [Fact]
    public async Task Receipt_ReconcilesDiscounts_LabelsTips_AndChargesTruthfully()
    {
        var rider = Rider();
        var driver = Driver();
        var at = DateTime.UtcNow.AddHours(-2);
        var promoDefinition = new PromoDefinition("TEST20", 20, 0, 0, 0, at.AddDays(-1), at.AddDays(1));
        var price = PricingTestData.Price(TripServiceTier.Car, distanceMeters: 600, durationSeconds: 180,
            at: at, promo: promoDefinition, membership: new MembershipBenefit(MembershipTier.Gold, 500, 50_000));
        var completed = await SeedCompletedAsync(
            rider, driver, at,
            TripServiceTier.Car, TripPaymentMethod.Card, stars: 5, tipMinor: 15_000,
            fare: FareSnapshot.FromPricing(price, at));
        using var client = Client(rider);

        using var receipt = await client.GetAsync($"/rides/{completed.TripId}/receipt");
        Assert.Equal(HttpStatusCode.OK, receipt.StatusCode);
        var body = await BodyAsync(receipt);
        var fare = body.GetProperty("fare");

        var gross = fare.GetProperty("grossBeforeDiscountMinor").GetInt64();
        var membership = fare.GetProperty("membershipDiscountMinor").GetInt64();
        var promo = fare.GetProperty("discountMinor").GetInt64();
        var fareMinor = fare.GetProperty("fareMinor").GetInt64();
        var adjustment = fare.GetProperty("pricing").GetProperty("minFareAdjustmentMinor").GetInt64();
        Assert.Equal(price.PromoDiscountMinor, promo);
        Assert.Equal(price.MembershipDiscountMinor, membership);
        Assert.All(new[] { gross, promo, membership, adjustment }, amount => Assert.True(amount > 0));
        Assert.Equal(gross - promo - membership + adjustment, fareMinor);
        Assert.Equal(membership,
            fare.GetProperty("pricing").GetProperty("membershipDiscountMinor").GetInt64());

        // Golden split identity: tax + commission + net == fare (VAT included,
        // commission 20% of fare - tax, net is the remainder).
        Assert.Equal(fareMinor,
            fare.GetProperty("taxMinor").GetInt64() +
            fare.GetProperty("commissionMinor").GetInt64() +
            fare.GetProperty("driverNetMinor").GetInt64());

        // CARD tips are recorded separately from collection.
        Assert.Equal(15_000, fare.GetProperty("tipMinor").GetInt64());
        Assert.Equal("RECORDED_NOT_COLLECTED", fare.GetProperty("tipStatus").GetString());
        Assert.Equal(fareMinor + 15_000, fare.GetProperty("totalMinor").GetInt64());

        Assert.Equal(0, fare.GetProperty("chargedMinor").GetInt64());
        Assert.Equal("AUTHORIZED", body.GetProperty("payment").GetProperty("status").GetString());
        Assert.False(body.TryGetProperty("cashCollection", out _));
    }

    [Fact]
    public async Task DriverEarningsTrips_AreIsolatedPaginatedTruthfulAndConsistent()
    {
        var driverA = Driver();
        var driverB = Driver();
        var cardTrip = await SeedCompletedAsync(
            Rider(), driverA, DateTime.UtcNow.AddHours(-2),
            TripServiceTier.Car, TripPaymentMethod.Card, stars: 5, tipMinor: 15_000);
        var cashTrip = await SeedCompletedAsync(
            Rider(), driverA, DateTime.UtcNow.AddHours(-1),
            TripServiceTier.Car, TripPaymentMethod.Cash);
        await SeedCompletedAsync(
            Rider(), driverB, DateTime.UtcNow.AddHours(-1),
            TripServiceTier.Car, TripPaymentMethod.Card);

        using var driverAUrl = Client(driverA, "Driver");
        using var page1 = await driverAUrl.GetAsync("driver/earnings/trips?limit=1");
        Assert.Equal(HttpStatusCode.OK, page1.StatusCode);
        var page1Body = await BodyAsync(page1);
        var items1 = page1Body.GetProperty("items");
        Assert.Equal(1, items1.GetArrayLength());

        var row = items1[0];
        Assert.Equal(cashTrip.TripId, row.GetProperty("tripId").GetGuid());
        Assert.Equal("CASH", row.GetProperty("paymentMethod").GetString());
        Assert.Equal("CASH_PENDING_COLLECTION", row.GetProperty("paymentStatus").GetString());
        Assert.False(row.GetProperty("cashConfirmed").GetBoolean());
        Assert.Equal("NONE", row.GetProperty("tipStatus").GetString());
        Assert.Equal("p1-v1", row.GetProperty("priceVersion").GetString());
        Assert.Equal("VND", row.GetProperty("currency").GetString());
        var cashRowFare = row.GetProperty("fareMinor").GetInt64();
        var cashRowNet = row.GetProperty("driverNetMinor").GetInt64();
        var cashRowCommission = row.GetProperty("commissionMinor").GetInt64();

        var nextCursor = page1Body.GetProperty("nextCursor").GetString();
        Assert.False(string.IsNullOrWhiteSpace(nextCursor));
        using var page2 = await driverAUrl.GetAsync($"driver/earnings/trips?limit=1&cursor={nextCursor}");
        Assert.Equal(HttpStatusCode.OK, page2.StatusCode);
        var page2Body = await BodyAsync(page2);
        var items2 = page2Body.GetProperty("items");
        Assert.Equal(1, items2.GetArrayLength());
        var row2 = items2[0];
        Assert.Equal(cardTrip.TripId, row2.GetProperty("tripId").GetGuid());
        Assert.Equal("CARD", row2.GetProperty("paymentMethod").GetString());
        Assert.Equal("AUTHORIZED", row2.GetProperty("paymentStatus").GetString());
        Assert.False(row2.GetProperty("cashConfirmed").GetBoolean());
        Assert.Equal("RECORDED_NOT_COLLECTED", row2.GetProperty("tipStatus").GetString());
        Assert.Equal(15_000, row2.GetProperty("tipMinor").GetInt64());
        Assert.True(!page2Body.TryGetProperty("nextCursor", out var lastCursor) || lastCursor.ValueKind == JsonValueKind.Null);

        // Aggregate consistency: per-trip rows sum to the summary projection.
        using var summary = await driverAUrl.GetAsync("driver/earnings/summary");
        Assert.Equal(HttpStatusCode.OK, summary.StatusCode);
        var summaryBody = await BodyAsync(summary);
        Assert.Equal(2, summaryBody.GetProperty("completedTrips").GetInt32());
        Assert.Equal(cashRowFare + row2.GetProperty("fareMinor").GetInt64(),
            summaryBody.GetProperty("grossFareMinor").GetInt64());
        Assert.Equal(cashRowNet + row2.GetProperty("driverNetMinor").GetInt64(),
            summaryBody.GetProperty("driverNetMinor").GetInt64());
        Assert.Equal(cashRowCommission + row2.GetProperty("commissionMinor").GetInt64(),
            summaryBody.GetProperty("commissionMinor").GetInt64());
        using var daily = await driverAUrl.GetAsync("driver/earnings/daily");
        Assert.Equal(HttpStatusCode.OK, daily.StatusCode);
        var days = (await BodyAsync(daily)).GetProperty("days");
        foreach (var field in new[] { "grossFareMinor", "commissionMinor", "driverNetMinor", "taxMinor", "tipsMinor", "capturedTrips" })
            Assert.Equal(summaryBody.GetProperty(field).GetInt64(), days.EnumerateArray().Sum(day => day.GetProperty(field).GetInt64()));

        // Driver isolation: B sees only their own trip, never A's.
        using var driverBUrl = Client(driverB, "Driver");
        using var pageB = await driverBUrl.GetAsync("driver/earnings/trips?limit=50");
        var pageBItems = (await BodyAsync(pageB)).GetProperty("items");
        Assert.Equal(1, pageBItems.GetArrayLength());
        Assert.Equal("CARD", pageBItems[0].GetProperty("paymentMethod").GetString());
    }

    [Fact]
    public async Task Earnings_marks_legacy_fares_in_history_and_aggregates()
    {
        var at = DateTime.UtcNow.AddHours(-2);
        var driver = Driver();
        var legacyFare = new FareSnapshot(55_000, "VND", P0FarePolicy.CarPriceVersion, at);
        var legacy = await SeedCompletedAsync(Rider(), driver, at, TripServiceTier.Car, fare: legacyFare);
        var current = await SeedCompletedAsync(Rider(), driver, at, TripServiceTier.Car);
        using var client = Client(driver, "Driver");

        using var history = await client.GetAsync("driver/earnings/trips");
        Assert.Equal(HttpStatusCode.OK, history.StatusCode);
        var rows = (await BodyAsync(history)).GetProperty("items").EnumerateArray()
            .ToDictionary(row => row.GetProperty("tripId").GetGuid());
        Assert.Equal(2, rows.Count);
        var legacyRow = rows[legacy.TripId];
        Assert.Equal(P0FarePolicy.CarPriceVersion, legacyRow.GetProperty("priceVersion").GetString());
        Assert.Equal(55_000, legacyRow.GetProperty("driverNetMinor").GetInt64());
        Assert.Equal(0, legacyRow.GetProperty("commissionMinor").GetInt64());
        Assert.Equal(0, legacyRow.GetProperty("taxMinor").GetInt64());
        Assert.Equal(PricingTable.P1V1, rows[current.TripId].GetProperty("priceVersion").GetString());

        using var summary = await client.GetAsync("driver/earnings/summary");
        Assert.Equal(HttpStatusCode.OK, summary.StatusCode);
        var totals = await BodyAsync(summary);
        Assert.Equal(1, totals.GetProperty("legacyTrips").GetInt32());
        Assert.Equal(1, Assert.Single(totals.GetProperty("byServiceTier").EnumerateArray()).GetProperty("legacyTrips").GetInt32());
        Assert.Equal(legacyFare.AmountMinor + current.Fare.EffectiveDriverNetMinor, totals.GetProperty("driverNetMinor").GetInt64());

        using var daily = await client.GetAsync("driver/earnings/daily");
        Assert.Equal(HttpStatusCode.OK, daily.StatusCode);
        var day = Assert.Single((await BodyAsync(daily)).GetProperty("days").EnumerateArray());
        Assert.Equal(1, day.GetProperty("legacyTrips").GetInt32());
        Assert.Equal(totals.GetProperty("driverNetMinor").GetInt64(), day.GetProperty("driverNetMinor").GetInt64());
    }
}
