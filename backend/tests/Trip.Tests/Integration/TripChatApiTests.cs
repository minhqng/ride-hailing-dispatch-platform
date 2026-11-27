using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Npgsql;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Integration;

// HTTP + PostgreSQL proofs for trip-scoped chat: participant authorization,
// active-state gate, validation, ordered cursor pagination, flood guard and
// database uniqueness. Auth uses the shared test-only header scheme.
[Collection(TripDatabaseCollection.Name)]
public sealed class TripChatApiTests : IClassFixture<TripApiFactory>
{
    private readonly TripPostgresFixture _db;
    private readonly TripApiFactory _factory;

    public TripChatApiTests(TripPostgresFixture db, TripApiFactory factory)
    {
        _db = db;
        _factory = factory;
    }

    private DbContextOptions<TripDbContext> Options =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(_db.ConnectionString).Options;

    private static string Rider() => "rider-chat-" + Guid.NewGuid().ToString("N");
    private static string Driver() => "driver-chat-" + Guid.NewGuid().ToString("N");

    private HttpClient Client(string? subject, string? role = "Rider")
    {
        var client = _factory.CreateClientWithDatabase(_db.ConnectionString);
        if (subject is not null) client.DefaultRequestHeaders.Add("X-Test-Sub", subject);
        if (role is not null) client.DefaultRequestHeaders.Add("X-Test-Role", role);
        return client;
    }

    private static async Task<JsonElement> BodyAsync(HttpResponseMessage response) =>
        JsonDocument.Parse(await response.Content.ReadAsStringAsync()).RootElement;

    private static string Str(JsonElement el, string name) =>
        el.TryGetProperty(name, out var v) ? v.GetString() ?? string.Empty : string.Empty;

    private async Task<global::Trip.Domain.Trip> SeedAsync(string rider, string driver, string state)
    {
        var at = DateTime.UtcNow.AddMinutes(-30);
        var trip = global::Trip.Domain.Trip.Create(
            Guid.NewGuid(), rider,
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            PricingTestData.Fare(TripServiceTier.Motorbike, at), at);
        var reservation = Guid.NewGuid();

        if (state != "MATCHING")
        {
            Assert.True(trip.RecordDriverReservation(driver, reservation, 0, at.AddSeconds(1)));
            if (state != "DRIVER_RESERVED")
            {
                Assert.True(trip.RecordDriverAccepted(driver, reservation, 0, at.AddSeconds(2)));
                if (state == "CANCELLED")
                {
                    trip.CancelBeforeStart(at.AddSeconds(3));
                }
                else if (state != "DRIVER_ACCEPTED")
                {
                    Assert.True(trip.RecordDriverArrived(driver, reservation, 0, at.AddSeconds(3)));
                    if (state != "DRIVER_ARRIVED")
                    {
                        Assert.True(trip.MarkPaymentAuthorized(
                            driver, reservation, 0, "auth-" + trip.TripId, at.AddSeconds(4)));
                        if (state != "READY_TO_START")
                        {
                            Assert.True(trip.StartTrip(driver, reservation, 0, at.AddSeconds(5)));
                            if (state != "IN_PROGRESS")
                            {
                                Assert.Equal("COMPLETED", state);
                                Assert.True(trip.CompleteTrip(driver, reservation, 0, at.AddSeconds(6)));
                            }
                        }
                    }
                }
            }
        }

        await using var db = new TripDbContext(Options);
        // The shared PostgreSQL container starts empty; migration normally
        // happens when the first API host is created. Tests seed rows first,
        // so make the schema explicit here (idempotent).
        await db.Database.MigrateAsync();
        await new TripRepository(db).AddAsync(trip);
        return trip;
    }

    [Fact]
    public async Task RiderAndAssignedDriver_ExchangeMessages_WithServerOwnedRoles()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, "DRIVER_ACCEPTED");
        using var riderClient = Client(rider);
        using var driverClient = Client(driver, "Driver");

        using var riderSend = await riderClient.PostAsJsonAsync(
            $"/rides/{trip.TripId}/messages",
            new { body = "  hello driver  ", senderRole = "DRIVER", senderId = driver });
        Assert.Equal(HttpStatusCode.Created, riderSend.StatusCode);
        var riderMessage = await BodyAsync(riderSend);
        Assert.Equal("RIDER", Str(riderMessage, "senderRole"));
        Assert.Equal(rider, Str(riderMessage, "senderId"));
        Assert.Equal("hello driver", Str(riderMessage, "body"));
        Assert.Equal(trip.TripId, riderMessage.GetProperty("tripId").GetGuid());
        Assert.NotEqual(Guid.Empty, riderMessage.GetProperty("id").GetGuid());
        Assert.Equal(DateTimeKind.Utc, riderMessage.GetProperty("createdAt").GetDateTime().Kind);

        using var driverSend = await driverClient.PostAsJsonAsync(
            $"/rides/{trip.TripId}/messages", new { body = "hi rider" });
        Assert.Equal(HttpStatusCode.Created, driverSend.StatusCode);
        var driverMessage = await BodyAsync(driverSend);
        Assert.Equal("DRIVER", Str(driverMessage, "senderRole"));
        Assert.Equal(driver, Str(driverMessage, "senderId"));

        using var read = await riderClient.GetAsync($"/rides/{trip.TripId}/messages");
        Assert.Equal(HttpStatusCode.OK, read.StatusCode);
        var page = await BodyAsync(read);
        var items = page.GetProperty("items");
        Assert.Equal(2, items.GetArrayLength());
        Assert.Equal("hello driver", Str(items[0], "body"));
        Assert.Equal("hi rider", Str(items[1], "body"));
        Assert.Equal(
            items[1].GetProperty("id").GetGuid(),
            page.GetProperty("nextAfterId").GetGuid());
    }

    [Theory]
    [InlineData("DRIVER_RESERVED")]
    [InlineData("DRIVER_ACCEPTED")]
    [InlineData("DRIVER_ARRIVED")]
    [InlineData("READY_TO_START")]
    [InlineData("IN_PROGRESS")]
    public async Task AssignedAndInProgressStates_AcceptMessages(string state)
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, state);
        using var client = Client(rider);

        using var response = await client.PostAsJsonAsync(
            $"/rides/{trip.TripId}/messages", new { body = "available" });

        Assert.Equal(HttpStatusCode.Created, response.StatusCode);
    }

    [Theory]
    [InlineData("MATCHING")]
    [InlineData("CANCELLED")]
    [InlineData("COMPLETED")]
    public async Task UnassignedOrTerminalStates_ReturnChatClosed(string state)
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, state);
        using var client = Client(rider);

        using var send = await client.PostAsJsonAsync(
            $"/rides/{trip.TripId}/messages", new { body = "hello?" });
        Assert.Equal(HttpStatusCode.Conflict, send.StatusCode);
        Assert.Equal("CHAT_CLOSED", Str(await BodyAsync(send), "code"));

        using var read = await client.GetAsync($"/rides/{trip.TripId}/messages");
        Assert.Equal(HttpStatusCode.Conflict, read.StatusCode);
        Assert.Equal("CHAT_CLOSED", Str(await BodyAsync(read), "code"));
    }

    [Fact]
    public async Task TerminalTrip_RejectsAssignedDriverToo()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, "COMPLETED");
        using var client = Client(driver, "Driver");

        using var send = await client.PostAsJsonAsync(
            $"/rides/{trip.TripId}/messages", new { body = "still there?" });

        Assert.Equal(HttpStatusCode.Conflict, send.StatusCode);
        Assert.Equal("CHAT_CLOSED", Str(await BodyAsync(send), "code"));
    }

    [Fact]
    public async Task UnrelatedRiderAndDriver_GetSameNotFound_AsMissingTrip()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, "IN_PROGRESS");
        using var otherRider = Client(Rider());
        using var otherDriver = Client(Driver(), "Driver");
        using var missing = Client(Rider());

        foreach (var client in new[] { otherRider, otherDriver, missing })
        {
            var tripId = ReferenceEquals(client, missing) ? Guid.NewGuid() : trip.TripId;
            using var send = await client.PostAsJsonAsync(
                $"/rides/{tripId}/messages", new { body = "probe" });
            using var read = await client.GetAsync($"/rides/{tripId}/messages");

            Assert.Equal(HttpStatusCode.NotFound, send.StatusCode);
            Assert.Equal(HttpStatusCode.NotFound, read.StatusCode);
            Assert.Equal("TRIP_NOT_FOUND", Str(await BodyAsync(send), "code"));
            Assert.Equal("TRIP_NOT_FOUND", Str(await BodyAsync(read), "code"));
        }
    }

    [Fact]
    public async Task AuthenticationAndRoleFailures_UseStableEnvelopes()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, "IN_PROGRESS");

        using var anonymous = Client(null, null);
        using var noRole = Client("chat-no-role", null);

        using var unauthenticated = await anonymous.GetAsync($"/rides/{trip.TripId}/messages");
        Assert.Equal(HttpStatusCode.Unauthorized, unauthenticated.StatusCode);
        Assert.Equal("UNAUTHENTICATED", Str(await BodyAsync(unauthenticated), "code"));

        using var forbidden = await noRole.GetAsync($"/rides/{trip.TripId}/messages");
        Assert.Equal(HttpStatusCode.Forbidden, forbidden.StatusCode);
        Assert.Equal("FORBIDDEN", Str(await BodyAsync(forbidden), "code"));
    }

    [Fact]
    public async Task Validation_RejectsBadBodiesLimitsAndCursors()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, "IN_PROGRESS");
        using var client = Client(rider);

        var invalidBodies = new object[]
        {
            new { body = (string?)null },
            new { body = "" },
            new { body = "   " },
            new { body = "bad\u0007body" },
            new { body = "line\nbreak" },
            new { body = new string('a', 501) },
        };
        foreach (var payload in invalidBodies)
        {
            using var response = await client.PostAsJsonAsync(
                $"/rides/{trip.TripId}/messages", payload);
            Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
            Assert.Equal("VALIDATION_FAILED", Str(await BodyAsync(response), "code"));
        }

        using var emptyLimit = await client.GetAsync($"/rides/{trip.TripId}/messages?limit=0");
        Assert.Equal(HttpStatusCode.BadRequest, emptyLimit.StatusCode);
        using var hugeLimit = await client.GetAsync($"/rides/{trip.TripId}/messages?limit=101");
        Assert.Equal(HttpStatusCode.BadRequest, hugeLimit.StatusCode);
        using var emptyCursor = await client.GetAsync(
            $"/rides/{trip.TripId}/messages?afterId={Guid.Empty}");
        Assert.Equal(HttpStatusCode.BadRequest, emptyCursor.StatusCode);

        using var boundary = await client.PostAsJsonAsync(
            $"/rides/{trip.TripId}/messages", new { body = new string('a', 500) });
        Assert.Equal(HttpStatusCode.Created, boundary.StatusCode);
    }

    [Fact]
    public async Task Pagination_IsOldestFirstExclusiveAndStable()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, "IN_PROGRESS");
        using var riderClient = Client(rider);
        using var driverClient = Client(driver, "Driver");

        for (var i = 0; i < 5; i++)
        {
            var client = i % 2 == 0 ? riderClient : driverClient;
            using var sent = await client.PostAsJsonAsync(
                $"/rides/{trip.TripId}/messages", new { body = $"message-{i}" });
            Assert.Equal(HttpStatusCode.Created, sent.StatusCode);
        }

        var seen = new List<Guid>();
        DateTime? previous = null;
        Guid? cursor = null;
        for (var pageNumber = 0; pageNumber < 3; pageNumber++)
        {
            var url = $"/rides/{trip.TripId}/messages?limit=2" +
                (cursor is null ? "" : $"&afterId={cursor}");
            using var response = await riderClient.GetAsync(url);
            Assert.Equal(HttpStatusCode.OK, response.StatusCode);
            var body = await BodyAsync(response);
            var items = body.GetProperty("items");
            foreach (var item in items.EnumerateArray())
            {
                var createdAt = item.GetProperty("createdAt").GetDateTime();
                if (previous is { } last) Assert.True(createdAt >= last);
                previous = createdAt;
                seen.Add(item.GetProperty("id").GetGuid());
            }

            if (pageNumber < 2) Assert.Equal(2, items.GetArrayLength());
            cursor = body.GetProperty("nextAfterId").GetGuid();
        }

        Assert.Equal(5, seen.Count);
        Assert.Equal(5, seen.Distinct().Count());

        using var finalPage = await riderClient.GetAsync(
            $"/rides/{trip.TripId}/messages?limit=2&afterId={cursor}");
        Assert.Equal(HttpStatusCode.OK, finalPage.StatusCode);
        var final = await BodyAsync(finalPage);
        Assert.Equal(0, final.GetProperty("items").GetArrayLength());
        Assert.Equal(JsonValueKind.Null, final.GetProperty("nextAfterId").ValueKind);
    }

    [Fact]
    public async Task AfterId_FromAnotherRide_IsRejectedWithoutLeaking()
    {
        var otherRider = Rider();
        var otherDriver = Driver();
        var otherTrip = await SeedAsync(otherRider, otherDriver, "IN_PROGRESS");
        using var otherClient = Client(otherRider);
        using var otherSend = await otherClient.PostAsJsonAsync(
            $"/rides/{otherTrip.TripId}/messages", new { body = "other ride" });
        var otherMessageId = (await BodyAsync(otherSend)).GetProperty("id").GetGuid();

        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, "IN_PROGRESS");
        using var client = Client(rider);

        using var response = await client.GetAsync(
            $"/rides/{trip.TripId}/messages?afterId={otherMessageId}");

        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.Equal("VALIDATION_FAILED", Str(await BodyAsync(response), "code"));
    }

    [Fact]
    public async Task RateLimit_IsTwentyPerSenderPerMinute()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, "IN_PROGRESS");
        using var client = Client(rider);

        for (var i = 0; i < 20; i++)
        {
            using var sent = await client.PostAsJsonAsync(
                $"/rides/{trip.TripId}/messages", new { body = $"flood-{i}" });
            Assert.Equal(HttpStatusCode.Created, sent.StatusCode);
        }

        using var limited = await client.PostAsJsonAsync(
            $"/rides/{trip.TripId}/messages", new { body = "flood-20" });
        Assert.Equal(HttpStatusCode.TooManyRequests, limited.StatusCode);
        Assert.Equal("CHAT_RATE_LIMITED", Str(await BodyAsync(limited), "code"));
        Assert.Equal("60", limited.Headers.RetryAfter?.ToString());

        using var driverClient = Client(driver, "Driver");
        using var driverSend = await driverClient.PostAsJsonAsync(
            $"/rides/{trip.TripId}/messages", new { body = "driver is separate" });
        Assert.Equal(HttpStatusCode.Created, driverSend.StatusCode);
    }

    [Fact]
    public async Task Pagination_HandlesMultipleMessagesWithTheSameTimestamp()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, "IN_PROGRESS");
        var at = new DateTime(2026, 11, 27, 12, 30, 0, DateTimeKind.Utc);
        await using (var db = new TripDbContext(Options))
        {
            db.ChatMessages.AddRange(
                TripChatMessage.Create(trip.TripId, rider, TripChatRoles.Rider, "same-1", at),
                TripChatMessage.Create(trip.TripId, driver, TripChatRoles.Driver, "same-2", at));
            await db.SaveChangesAsync();
        }

        using var client = Client(rider);
        using var first = await client.GetAsync($"/rides/{trip.TripId}/messages?limit=1");
        var firstBody = await BodyAsync(first);
        Assert.Equal(1, firstBody.GetProperty("items").GetArrayLength());
        var firstId = firstBody.GetProperty("items")[0].GetProperty("id").GetGuid();

        using var second = await client.GetAsync(
            $"/rides/{trip.TripId}/messages?limit=1&afterId={firstId}");
        var secondBody = await BodyAsync(second);
        var secondItems = secondBody.GetProperty("items");
        Assert.Equal(1, secondItems.GetArrayLength());
        var secondId = secondItems[0].GetProperty("id").GetGuid();

        Assert.NotEqual(firstId, secondId);
        Assert.Equal(2, new[] { firstId, secondId }.Distinct().Count());
        Assert.Equal(
            new[] { "same-1", "same-2" },
            new[]
            {
                Str(firstBody.GetProperty("items")[0], "body"),
                Str(secondItems[0], "body"),
            }.OrderBy(x => x, StringComparer.Ordinal));
    }

    [Fact]
    public async Task DuplicateMessageId_IsRejectedByThePrimaryKey()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, "IN_PROGRESS");
        var messageId = Guid.NewGuid();

        await using var connection = new NpgsqlConnection(_db.ConnectionString);
        await connection.OpenAsync();
        await using var command = new NpgsqlCommand("""
            INSERT INTO trip_chat_messages (id, trip_id, sender_id, sender_role, body, created_at)
            VALUES (@id, @trip_id, @sender_id, 'RIDER', 'duplicate', now());
            """, connection);
        command.Parameters.AddWithValue("id", messageId);
        command.Parameters.AddWithValue("trip_id", trip.TripId);
        command.Parameters.AddWithValue("sender_id", rider);
        Assert.Equal(1, await command.ExecuteNonQueryAsync());

        var error = await Assert.ThrowsAsync<PostgresException>(
            () => command.ExecuteNonQueryAsync());
        Assert.Equal("23505", error.SqlState);
    }
}
