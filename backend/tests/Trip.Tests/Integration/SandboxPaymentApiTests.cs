using System.Globalization;
using System.Net;
using System.Security.Cryptography;
using System.Text.Json;
using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Npgsql;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Trip.Tests.TestAuth;

namespace Trip.Tests.Integration;

[Collection(TripDatabaseCollection.Name)]
public sealed class SandboxPaymentApiTests(TripPostgresFixture postgres) : IAsyncLifetime
{
    private const string Secret = "sandbox-api-test-secret-6b1d4f4a2e9c";
    private string tripConnection = "";
    private WebApplicationFactory<Program> enabledHost = null!;
    private WebApplicationFactory<Program> disabledHost = null!;

    private DbContextOptions<TripDbContext> TripOptions =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(tripConnection).Options;

    public async Task InitializeAsync()
    {
        var schema = "sandbox_trip_" + Guid.NewGuid().ToString("N");
        await using (var connection = new NpgsqlConnection(postgres.ConnectionString))
        {
            await connection.OpenAsync();
            await using var command = new NpgsqlCommand("CREATE SCHEMA " + schema, connection);
            await command.ExecuteNonQueryAsync();
        }

        tripConnection = new NpgsqlConnectionStringBuilder(postgres.ConnectionString)
        {
            SearchPath = schema,
        }.ConnectionString;

        await using (var db = new TripDbContext(TripOptions))
            await db.Database.MigrateAsync();

        enabledHost = CreateHost(enabled: true);
        disabledHost = CreateHost(enabled: false);
    }

    public async Task DisposeAsync()
    {
        await enabledHost.DisposeAsync();
        await disabledHost.DisposeAsync();
    }

    private WebApplicationFactory<Program> CreateHost(bool enabled)
    {
        var key = Convert.ToBase64String(RandomNumberGenerator.GetBytes(48));
        var settings = new Dictionary<string, string?>
        {
            ["Authentication:Issuer"] = "sandbox-api-test-issuer",
            ["Authentication:Audience"] = "sandbox-api-test-api",
            ["Authentication:SigningKey"] = key,
            ["Pricing:ValhallaBaseUrl"] = "",
            ["Pricing:AllowStraightLineFallback"] = "true",
            ["Pricing:Surge:Enabled"] = "false",
            ["Payment:Sandbox:Enabled"] = enabled ? "true" : "false",
            ["Payment:Sandbox:Secret"] = Secret,
            ["Payment:Sandbox:PublicBaseUrl"] = "",
            ["ConnectionStrings:TripDatabase"] = tripConnection,
        };

        var host = new WebApplicationFactory<Program>().WithWebHostBuilder(b =>
        {
            b.UseEnvironment("Development");
            foreach (var setting in settings) b.UseSetting(setting.Key, setting.Value);
            b.ConfigureAppConfiguration((_, c) => c.AddInMemoryCollection(settings));
            b.ConfigureTestServices(services =>
            {
                var descriptor = services.SingleOrDefault(
                    d => d.ServiceType == typeof(DbContextOptions<TripDbContext>));
                if (descriptor is not null) services.Remove(descriptor);
                services.AddDbContext<TripDbContext>(o => o.UseNpgsql(tripConnection));

                services.AddAuthentication(options =>
                {
                    options.DefaultAuthenticateScheme = TestAuthHandler.Scheme;
                    options.DefaultChallengeScheme = TestAuthHandler.Scheme;
                }).AddScheme<AuthenticationSchemeOptions, TestAuthHandler>(
                    TestAuthHandler.Scheme, _ => { });
            });
        });
        host.UseKestrel(o => o.Listen(IPAddress.Loopback, 0));
        return host;
    }

    private HttpClient RiderClient(WebApplicationFactory<Program> host, string riderId)
    {
        var client = host.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", riderId);
        client.DefaultRequestHeaders.Add("X-Test-Role", "Rider");
        return client;
    }

    private sealed record CompletedSeed(
        Trip.Domain.Trip Trip, string RiderId, string DriverId, long FareMinor);

    private HttpClient DriverClient(WebApplicationFactory<Program> host, string driverId)
    {
        var client = host.CreateClient();
        client.DefaultRequestHeaders.Add("X-Test-Sub", driverId);
        client.DefaultRequestHeaders.Add("X-Test-Role", "Driver");
        return client;
    }

    private async Task<CompletedSeed> SeedCompletedAsync(long? tipMinor = null)
    {
        var riderId = "sandbox-rider-" + Guid.NewGuid().ToString("N");
        var driverId = "sandbox-driver-" + Guid.NewGuid().ToString("N");
        var at = DateTime.UtcNow.AddMinutes(-10);
        var fare = PricingTestData.Fare(TripServiceTier.Car, at);
        var trip = Trip.Domain.Trip.Create(
            Guid.NewGuid(), riderId, PricingTestData.Pickup, PricingTestData.Dropoff,
            fare, at, TripServiceTier.Car, TripPaymentMethod.Cash);
        var reservation = Guid.NewGuid();
        Assert.True(trip.RecordDriverReservation(driverId, reservation, 0, at.AddMinutes(1)));
        Assert.True(trip.RecordDriverAccepted(driverId, reservation, 0, at.AddMinutes(2)));
        Assert.True(trip.RecordDriverArrived(driverId, reservation, 0, at.AddMinutes(3)));
        Assert.True(trip.MarkPaymentAuthorized(
            driverId, reservation, 0,
            $"trip:{trip.TripId:N}:authorize:v1", at.AddMinutes(4)));
        Assert.True(trip.StartTrip(driverId, reservation, 0, at.AddMinutes(5)));
        Assert.True(trip.CompleteTrip(driverId, reservation, 0, at.AddMinutes(6)));

        await using (var db = new TripDbContext(TripOptions))
        {
            await new TripRepository(db).AddAsync(trip);
            if (tipMinor is { } tip)
            {
                db.Ratings.Add(TripRating.Create(trip.TripId, riderId, driverId, 5, tip, at.AddMinutes(7)));
                await db.SaveChangesAsync();
            }
        }
        return new(trip, riderId, driverId, fare.AmountMinor);
    }

    private async Task<Trip.Domain.Trip> SeedCancelledAsync()
    {
        var at = DateTime.UtcNow.AddMinutes(-5);
        var fare = PricingTestData.Fare(TripServiceTier.Car, at);
        var trip = Trip.Domain.Trip.Create(
            Guid.NewGuid(), "sandbox-rider-" + Guid.NewGuid().ToString("N"),
            PricingTestData.Pickup, PricingTestData.Dropoff,
            fare, at, TripServiceTier.Car, TripPaymentMethod.Cash);
        Assert.True(trip.CancelBeforeStart(at.AddMinutes(1)).Applied);
        await using (var db = new TripDbContext(TripOptions))
            await new TripRepository(db).AddAsync(trip);
        return trip;
    }

    private async Task<JsonElement> StartSessionAsync(HttpClient rider, Guid tripId)
    {
        using var response = await rider.PostAsync($"rides/{tripId}/sandbox-payment", null);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        return await JsonAsync(response);
    }

    private static async Task<JsonElement> JsonAsync(HttpResponseMessage response)
    {
        using var document = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        return document.RootElement.Clone();
    }

    private static FormUrlEncodedContent SignedForm(
        Guid sessionId, string outcome, string? issuedAt = null)
    {
        var at = issuedAt ?? DateTimeOffset.UtcNow.ToString("O", CultureInfo.InvariantCulture);
        var signature = SandboxPaymentSignature.Sign(Secret, sessionId, outcome, at);
        return new FormUrlEncodedContent(new Dictionary<string, string>
        {
            ["sessionId"] = sessionId.ToString("D"),
            ["outcome"] = outcome,
            ["issuedAt"] = at,
            ["signature"] = signature,
        });
    }

    [Fact]
    public async Task Matching_trip_cannot_open_a_checkout()
    {
        var at = DateTime.UtcNow.AddMinutes(-1);
        var trip = Trip.Domain.Trip.Create(
            Guid.NewGuid(), "rider-" + Guid.NewGuid().ToString("N"),
            PricingTestData.Pickup, PricingTestData.Dropoff,
            PricingTestData.Fare(TripServiceTier.Car, at), at, TripServiceTier.Car, TripPaymentMethod.Cash);
        await using var db = new TripDbContext(TripOptions);
        await new TripRepository(db).AddAsync(trip);
        using var rider = RiderClient(enabledHost, trip.RiderId);
        using var response = await rider.PostAsync($"rides/{trip.TripId}/sandbox-payment", null);
        Assert.Equal(HttpStatusCode.Conflict, response.StatusCode);
        Assert.False(await db.SandboxPaymentSessions.AnyAsync(x => x.TripId == trip.TripId));
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task First_settlement_blocks_the_other_channel_even_with_an_open_checkout(bool cashFirst)
    {
        var seed = await SeedCompletedAsync();
        using var rider = RiderClient(enabledHost, seed.RiderId);
        using var driver = enabledHost.CreateClient();
        driver.DefaultRequestHeaders.Add("X-Test-Sub", seed.DriverId);
        driver.DefaultRequestHeaders.Add("X-Test-Role", "Driver");
        using var browser = enabledHost.CreateClient();
        var id = seed.Trip.TripId;
        var session = await StartSessionAsync(rider, id);
        var sessionId = session.GetProperty("sessionId").GetGuid();
        var cashUrl = $"rides/{id}/cash-collected";
        if (cashFirst)
        {
            using var cash = await driver.PostAsync(cashUrl, null);
            Assert.Equal(HttpStatusCode.OK, cash.StatusCode);
            using var restart = await rider.PostAsync($"rides/{id}/sandbox-payment", null);
            Assert.Equal(HttpStatusCode.Conflict, restart.StatusCode);
            var html = await browser.GetStringAsync($"sandbox/checkout/{sessionId}");
            Assert.DoesNotContain("action=\"/sandbox/ipn\"", html);
        }
        using var signed = SignedForm(sessionId, "PAID");
        using var callback = await browser.PostAsync("sandbox/ipn", signed);
        Assert.Equal(HttpStatusCode.OK, callback.StatusCode);
        if (!cashFirst)
        {
            using var cash = await driver.PostAsync(cashUrl, null);
            Assert.Equal(HttpStatusCode.Conflict, cash.StatusCode);
        }
        await using var db = new TripDbContext(TripOptions);
        var row = await db.Trips.SingleAsync(t => t.TripId == id);
        Assert.Equal(cashFirst, row.CashCollectedAt.HasValue);
        Assert.Equal(cashFirst, await db.CashCollections.AnyAsync(c => c.TripId == id));
        Assert.Equal(!cashFirst, row.OnlinePaidAt.HasValue);
        var saved = await db.SandboxPaymentSessions.SingleAsync(x => x.SessionId == sessionId);
        Assert.Equal(cashFirst ? "CANCELLED" : "PAID", saved.Status);
    }

    [Fact]
    public async Task Start_checkout_ipn_status_and_receipt_show_online_paid()
    {
        var seed = await SeedCompletedAsync();
        using var rider = RiderClient(enabledHost, seed.RiderId);
        using var browser = enabledHost.CreateClient();

        var started = await StartSessionAsync(rider, seed.Trip.TripId);
        var sessionId = started.GetProperty("sessionId").GetGuid();
        Assert.Equal("PENDING", started.GetProperty("status").GetString());
        Assert.Equal(seed.FareMinor, started.GetProperty("amountMinor").GetInt64());
        Assert.Equal("VND", started.GetProperty("currency").GetString());
        var expiresAt = started.GetProperty("expiresAt").GetDateTime();
        Assert.InRange(expiresAt, DateTime.UtcNow.AddMinutes(14), DateTime.UtcNow.AddMinutes(16));

        var checkoutUrl = started.GetProperty("checkoutUrl").GetString();
        Assert.NotNull(checkoutUrl);
        Assert.StartsWith("http://", checkoutUrl);
        Assert.EndsWith($"/sandbox/checkout/{sessionId:D}", checkoutUrl);

        using var checkout = await browser.GetAsync(checkoutUrl);
        Assert.Equal(HttpStatusCode.OK, checkout.StatusCode);
        Assert.Equal("text/html", checkout.Content.Headers.ContentType?.MediaType);
        var checkoutHtml = await checkout.Content.ReadAsStringAsync();
        Assert.Contains("Cổng thanh toán giả lập", checkoutHtml);
        Assert.Contains("không phải giao dịch thật", checkoutHtml);
        Assert.Contains("viewport", checkoutHtml);
        Assert.Contains("Thanh toán thử", checkoutHtml);
        Assert.Contains("Huỷ", checkoutHtml);
        Assert.Contains(
            seed.FareMinor.ToString("N0", CultureInfo.InvariantCulture), checkoutHtml);

        using var ipn = await browser.PostAsync(
            "sandbox/ipn", SignedForm(sessionId, SandboxPaymentStatus.Paid));
        Assert.Equal(HttpStatusCode.OK, ipn.StatusCode);
        Assert.Equal("text/html", ipn.Content.Headers.ContentType?.MediaType);
        var paidHtml = await ipn.Content.ReadAsStringAsync();
        Assert.Contains($"toi://payment/return?tripId={seed.Trip.TripId:D}", paidHtml);
        Assert.Contains(
            seed.FareMinor.ToString("N0", CultureInfo.InvariantCulture), paidHtml);

        using var status = await rider.GetAsync($"rides/{seed.Trip.TripId}/sandbox-payment");
        Assert.Equal(HttpStatusCode.OK, status.StatusCode);
        var statusJson = await JsonAsync(status);
        Assert.Equal("PAID", statusJson.GetProperty("status").GetString());
        Assert.Equal(sessionId, statusJson.GetProperty("sessionId").GetGuid());
        Assert.NotEqual(JsonValueKind.Null, statusJson.GetProperty("paidAt").ValueKind);

        using var receipt = await rider.GetAsync($"rides/{seed.Trip.TripId}/receipt");
        Assert.Equal(HttpStatusCode.OK, receipt.StatusCode);
        var receiptJson = await JsonAsync(receipt);
        Assert.Equal("ONLINE_PAID",
            receiptJson.GetProperty("payment").GetProperty("status").GetString());
        Assert.True(receiptJson.GetProperty("onlinePaid").GetBoolean());
        Assert.NotEqual(JsonValueKind.Null,
            receiptJson.GetProperty("onlinePaidAt").ValueKind);
        Assert.Equal(seed.FareMinor,
            receiptJson.GetProperty("fare").GetProperty("chargedMinor").GetInt64());

        await using var db = new TripDbContext(TripOptions);
        var session = await db.SandboxPaymentSessions.AsNoTracking()
            .SingleAsync(x => x.SessionId == sessionId);
        var row = await db.Trips.AsNoTracking()
            .SingleAsync(x => x.TripId == seed.Trip.TripId);
        Assert.Equal("PAID", session.Status);
        Assert.NotNull(session.PaidAt);
        Assert.Equal(sessionId, row.OnlinePaymentSessionId);
        Assert.Equal(session.PaidAt, row.OnlinePaidAt);
    }

    [Fact]
    public async Task Online_payment_of_a_cash_trip_settles_the_fare_and_leaves_the_tip_uncollected()
    {
        const long tip = 15_000;
        var seed = await SeedCompletedAsync(tip);
        using var rider = RiderClient(enabledHost, seed.RiderId);
        using var driver = DriverClient(enabledHost, seed.DriverId);
        using var browser = enabledHost.CreateClient();

        // Unpaid cash: the tip goes with the cash handover.
        var receipt = await ReceiptAsync(rider, seed.Trip.TripId);
        Assert.Equal("CASH_PENDING_COLLECTION",
            receipt.GetProperty("payment").GetProperty("status").GetString());
        Assert.Equal("OUT_OF_BAND", receipt.GetProperty("fare").GetProperty("tipStatus").GetString());
        var item = await EarningsTripAsync(driver);
        Assert.Equal("CASH_PENDING_COLLECTION", item.GetProperty("paymentStatus").GetString());
        Assert.Equal("OUT_OF_BAND", item.GetProperty("tipStatus").GetString());

        var started = await StartSessionAsync(rider, seed.Trip.TripId);
        Assert.Equal(seed.FareMinor, started.GetProperty("amountMinor").GetInt64());
        using var ipn = await browser.PostAsync("sandbox/ipn",
            SignedForm(started.GetProperty("sessionId").GetGuid(), SandboxPaymentStatus.Paid));
        Assert.Equal(HttpStatusCode.OK, ipn.StatusCode);

        // Paid online: the fare is settled, the tip was never part of the charge.
        receipt = await ReceiptAsync(rider, seed.Trip.TripId);
        Assert.Equal("ONLINE_PAID", receipt.GetProperty("payment").GetProperty("status").GetString());
        Assert.Equal(seed.FareMinor, receipt.GetProperty("fare").GetProperty("chargedMinor").GetInt64());
        Assert.Equal("RECORDED_NOT_COLLECTED",
            receipt.GetProperty("fare").GetProperty("tipStatus").GetString());

        item = await EarningsTripAsync(driver);
        Assert.Equal(seed.Trip.TripId, item.GetProperty("tripId").GetGuid());
        Assert.Equal("CASH", item.GetProperty("paymentMethod").GetString());
        Assert.Equal("ONLINE_PAID", item.GetProperty("paymentStatus").GetString());
        Assert.False(item.GetProperty("cashConfirmed").GetBoolean());
        Assert.True(item.GetProperty("onlinePaid").GetBoolean());
        Assert.Equal(tip, item.GetProperty("tipMinor").GetInt64());
        Assert.Equal("RECORDED_NOT_COLLECTED", item.GetProperty("tipStatus").GetString());
    }

    private static async Task<JsonElement> ReceiptAsync(HttpClient rider, Guid tripId)
    {
        using var response = await rider.GetAsync($"rides/{tripId}/receipt");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        return await JsonAsync(response);
    }

    private static async Task<JsonElement> EarningsTripAsync(HttpClient driver)
    {
        using var response = await driver.GetAsync("driver/earnings/trips");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        return Assert.Single((await JsonAsync(response)).GetProperty("items").EnumerateArray());
    }

    [Fact]
    public async Task Replayed_ipn_is_idempotent_and_never_rewrites_the_first_timestamp()
    {
        var seed = await SeedCompletedAsync();
        using var rider = RiderClient(enabledHost, seed.RiderId);
        using var browser = enabledHost.CreateClient();
        var started = await StartSessionAsync(rider, seed.Trip.TripId);
        var sessionId = started.GetProperty("sessionId").GetGuid();

        var issuedAt = DateTimeOffset.UtcNow.ToString("O", CultureInfo.InvariantCulture);
        using (var first = await browser.PostAsync(
            "sandbox/ipn", SignedForm(sessionId, SandboxPaymentStatus.Paid, issuedAt)))
        {
            Assert.Equal(HttpStatusCode.OK, first.StatusCode);
        }

        DateTime? firstPaidAt;
        DateTime? firstSessionPaidAt;
        await using (var db = new TripDbContext(TripOptions))
        {
            firstPaidAt = (await db.Trips.AsNoTracking()
                .SingleAsync(x => x.TripId == seed.Trip.TripId)).OnlinePaidAt;
            firstSessionPaidAt = (await db.SandboxPaymentSessions.AsNoTracking()
                .SingleAsync(x => x.SessionId == sessionId)).PaidAt;
        }
        Assert.NotNull(firstPaidAt);
        Assert.Equal(firstPaidAt, firstSessionPaidAt);

        string firstHtml;
        using (var replay = await browser.PostAsync(
            "sandbox/ipn", SignedForm(sessionId, SandboxPaymentStatus.Paid, issuedAt)))
        {
            Assert.Equal(HttpStatusCode.OK, replay.StatusCode);
            firstHtml = await replay.Content.ReadAsStringAsync();
        }

        // A second, freshly signed form for the same session still converges on
        // the original page and the original money fact.
        using (var later = await browser.PostAsync(
            "sandbox/ipn", SignedForm(sessionId, SandboxPaymentStatus.Paid)))
        {
            Assert.Equal(HttpStatusCode.OK, later.StatusCode);
            Assert.Equal(firstHtml, await later.Content.ReadAsStringAsync());
        }

        await using (var db = new TripDbContext(TripOptions))
        {
            var row = await db.Trips.AsNoTracking()
                .SingleAsync(x => x.TripId == seed.Trip.TripId);
            var session = await db.SandboxPaymentSessions.AsNoTracking()
                .SingleAsync(x => x.SessionId == sessionId);
            Assert.Equal(firstPaidAt, row.OnlinePaidAt);
            Assert.Equal(firstSessionPaidAt, session.PaidAt);
            Assert.Equal(1, await db.SandboxPaymentSessions.AsNoTracking()
                .CountAsync(x => x.TripId == seed.Trip.TripId));
        }
    }

    [Fact]
    public async Task Tampered_signature_is_rejected_without_paying()
    {
        var seed = await SeedCompletedAsync();
        using var rider = RiderClient(enabledHost, seed.RiderId);
        using var browser = enabledHost.CreateClient();
        var started = await StartSessionAsync(rider, seed.Trip.TripId);
        var sessionId = started.GetProperty("sessionId").GetGuid();

        var issuedAt = DateTimeOffset.UtcNow.ToString("O", CultureInfo.InvariantCulture);
        var valid = SandboxPaymentSignature.Sign(
            Secret, sessionId, SandboxPaymentStatus.Paid, issuedAt);
        var tampered = valid[..^1] + (valid[^1] == '0' ? '1' : '0');
        using var response = await browser.PostAsync("sandbox/ipn",
            new FormUrlEncodedContent(new Dictionary<string, string>
            {
                ["sessionId"] = sessionId.ToString("D"),
                ["outcome"] = SandboxPaymentStatus.Paid,
                ["issuedAt"] = issuedAt,
                ["signature"] = tampered,
            }));
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.Equal("INVALID_SIGNATURE", (await JsonAsync(response)).GetProperty("code").GetString());

        using var status = await rider.GetAsync($"rides/{seed.Trip.TripId}/sandbox-payment");
        Assert.Equal("PENDING", (await JsonAsync(status)).GetProperty("status").GetString());
        await using var db = new TripDbContext(TripOptions);
        Assert.Null((await db.Trips.AsNoTracking()
            .SingleAsync(x => x.TripId == seed.Trip.TripId)).OnlinePaidAt);
        Assert.Null((await db.SandboxPaymentSessions.AsNoTracking()
            .SingleAsync(x => x.SessionId == sessionId)).PaidAt);
    }

    [Fact]
    public async Task Stale_signature_is_rejected()
    {
        var seed = await SeedCompletedAsync();
        using var rider = RiderClient(enabledHost, seed.RiderId);
        using var browser = enabledHost.CreateClient();
        var started = await StartSessionAsync(rider, seed.Trip.TripId);
        var sessionId = started.GetProperty("sessionId").GetGuid();
        var staleAt = DateTimeOffset.UtcNow.AddMinutes(-6)
            .ToString("O", CultureInfo.InvariantCulture);

        using var response = await browser.PostAsync(
            "sandbox/ipn", SignedForm(sessionId, SandboxPaymentStatus.Paid, staleAt));
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.Equal("STALE_SIGNATURE", (await JsonAsync(response)).GetProperty("code").GetString());
    }

    [Fact]
    public async Task Disabled_flag_and_foreign_rider_are_rejected_with_stable_codes()
    {
        var seed = await SeedCompletedAsync();
        using var disabledRider = RiderClient(disabledHost, seed.RiderId);
        using var disabledResponse = await disabledRider.PostAsync(
            $"rides/{seed.Trip.TripId}/sandbox-payment", null);
        Assert.Equal(HttpStatusCode.Conflict, disabledResponse.StatusCode);
        Assert.Equal("SANDBOX_DISABLED",
            (await JsonAsync(disabledResponse)).GetProperty("code").GetString());

        using var foreignRider = RiderClient(enabledHost, "sandbox-foreign-" + Guid.NewGuid().ToString("N"));
        using var foreignResponse = await foreignRider.PostAsync(
            $"rides/{seed.Trip.TripId}/sandbox-payment", null);
        Assert.Equal(HttpStatusCode.NotFound, foreignResponse.StatusCode);
        Assert.Equal("ACTIVE_TRIP_NOT_FOUND",
            (await JsonAsync(foreignResponse)).GetProperty("code").GetString());
    }

    [Fact]
    public async Task Cancelled_trip_cannot_start_an_online_payment()
    {
        var trip = await SeedCancelledAsync();
        using var rider = RiderClient(enabledHost, trip.RiderId);
        using var response = await rider.PostAsync(
            $"rides/{trip.TripId}/sandbox-payment", null);
        Assert.Equal(HttpStatusCode.Conflict, response.StatusCode);
        Assert.Equal("PAYMENT_NOT_APPLICABLE",
            (await JsonAsync(response)).GetProperty("code").GetString());
    }

    [Fact]
    public async Task Checkout_page_renders_server_generated_signatures_and_closes_expired_sessions()
    {
        var seed = await SeedCompletedAsync();
        using var rider = RiderClient(enabledHost, seed.RiderId);
        using var browser = enabledHost.CreateClient();
        var started = await StartSessionAsync(rider, seed.Trip.TripId);
        var sessionId = started.GetProperty("sessionId").GetGuid();
        var checkoutUrl = started.GetProperty("checkoutUrl").GetString()!;

        using var checkout = await browser.GetAsync(checkoutUrl);
        var html = await checkout.Content.ReadAsStringAsync();
        Assert.Contains("name=\"signature\"", html);
        Assert.Contains("name=\"outcome\" value=\"PAID\"", html);
        Assert.Contains("name=\"outcome\" value=\"CANCELLED\"", html);

        // Expire the row directly, then re-render: the page must be closed.
        await using (var db = new TripDbContext(TripOptions))
        {
            await db.Database.ExecuteSqlInterpolatedAsync(
                $"UPDATE sandbox_payment_sessions SET expires_at = {DateTime.UtcNow.AddMinutes(-1)} WHERE session_id = {sessionId}");
        }

        using var closed = await browser.GetAsync(checkoutUrl);
        Assert.Equal(HttpStatusCode.OK, closed.StatusCode);
        var closedHtml = await closed.Content.ReadAsStringAsync();
        Assert.Contains("Phiên thanh toán đã hết hạn", closedHtml);
        Assert.DoesNotContain("Thanh toán thử", closedHtml);
    }
}
