using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Integration;

// HTTP + PostgreSQL proofs for chat receipts and retry-safe sends: monotonic
// per-participant read cursors, unread badges, other-participant visibility,
// clientMessageId replay/conflict and terminal/auth gates.
[Collection(TripDatabaseCollection.Name)]
public sealed class TripChatReceiptsApiTests : IClassFixture<TripApiFactory>
{
    private readonly TripPostgresFixture _db;
    private readonly TripApiFactory _factory;

    public TripChatReceiptsApiTests(TripPostgresFixture db, TripApiFactory factory)
    {
        _db = db;
        _factory = factory;
    }

    private DbContextOptions<TripDbContext> Options =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(_db.ConnectionString).Options;

    private static string Rider() => "rider-receipts-" + Guid.NewGuid().ToString("N");
    private static string Driver() => "driver-receipts-" + Guid.NewGuid().ToString("N");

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

    private async Task<global::Trip.Domain.Trip> SeedAsync(
        string rider, string driver, string state)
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
        await db.Database.MigrateAsync();
        await new TripRepository(db).AddAsync(trip);
        await db.SaveChangesAsync();
        return trip;
    }

    private static TripChatMessage Message(
        Guid tripId, string senderId, string role, string body, DateTime at) =>
        TripChatMessage.Create(tripId, senderId, role, body, at);

    private static async Task<JsonElement> SendAsync(
        HttpClient client, Guid tripId, string body, string? clientMessageId = null)
    {
        using var response = await client.PostAsJsonAsync(
            $"/rides/{tripId}/messages", new { body, clientMessageId });
        Assert.True(
            response.StatusCode is HttpStatusCode.Created or HttpStatusCode.OK,
            $"Unexpected send status {response.StatusCode}: {await response.Content.ReadAsStringAsync()}");
        return await BodyAsync(response);
    }

    [Fact]
    public async Task Read_Advances_Idempotent_AndNeverMovesBackwards()
    {
        var rider = Rider();
        var driver = Driver();
        var at = new DateTime(2026, 11, 27, 12, 0, 0, DateTimeKind.Utc);
        var trip = await SeedAsync(rider, driver, "IN_PROGRESS");
        await using (var db = new TripDbContext(Options))
        {
            db.ChatMessages.AddRange(
                Message(trip.TripId, rider, TripChatRoles.Rider, "r1", at),
                Message(trip.TripId, driver, TripChatRoles.Driver, "d1", at.AddSeconds(1)),
                Message(trip.TripId, rider, TripChatRoles.Rider, "r2", at.AddSeconds(2)));
            await db.SaveChangesAsync();
        }

        using var client = Client(rider);
        List<TripChatMessage> messages;
        await using (var db = new TripDbContext(Options))
        {
            messages = await db.ChatMessages.AsNoTracking()
                .Where(x => x.TripId == trip.TripId)
                .OrderBy(x => x.CreatedAt)
                .ToListAsync();
        }

        using var first = await client.PostAsJsonAsync(
            $"/rides/{trip.TripId}/messages/read",
            new { lastMessageId = messages[1].MessageId });
        Assert.Equal(HttpStatusCode.OK, first.StatusCode);
        var firstBody = await BodyAsync(first);
        Assert.Equal(messages[1].MessageId, firstBody.GetProperty("lastReadMessageId").GetGuid());
        Assert.Equal(0, firstBody.GetProperty("unreadCount").GetInt32());
        Assert.Equal(DateTimeKind.Utc, firstBody.GetProperty("lastReadAt").GetDateTime().Kind);
        var firstReadAt = firstBody.GetProperty("lastReadAt").GetDateTime();

        using var replay = await client.PostAsJsonAsync(
            $"/rides/{trip.TripId}/messages/read",
            new { lastMessageId = messages[1].MessageId });
        Assert.Equal(HttpStatusCode.OK, replay.StatusCode);
        var replayBody = await BodyAsync(replay);
        Assert.Equal(messages[1].MessageId, replayBody.GetProperty("lastReadMessageId").GetGuid());
        Assert.Equal(firstReadAt, replayBody.GetProperty("lastReadAt").GetDateTime());

        using var backwards = await client.PostAsJsonAsync(
            $"/rides/{trip.TripId}/messages/read",
            new { lastMessageId = messages[0].MessageId });
        Assert.Equal(HttpStatusCode.OK, backwards.StatusCode);
        var backwardsBody = await BodyAsync(backwards);
        Assert.Equal(messages[1].MessageId, backwardsBody.GetProperty("lastReadMessageId").GetGuid());
        Assert.Equal(firstReadAt, backwardsBody.GetProperty("lastReadAt").GetDateTime());
    }

    [Fact]
    public async Task Read_RejectsCrossTripAndUnknownMessages_WithoutWriting()
    {
        var otherRider = Rider();
        var otherDriver = Driver();
        var otherTrip = await SeedAsync(otherRider, otherDriver, "IN_PROGRESS");
        using var otherClient = Client(otherRider);
        var otherMessage = await SendAsync(otherClient, otherTrip.TripId, "other ride");

        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, "IN_PROGRESS");
        using var client = Client(rider);

        foreach (var messageId in new[]
        {
            otherMessage.GetProperty("id").GetGuid(),
            Guid.NewGuid(),
        })
        {
            using var response = await client.PostAsJsonAsync(
                $"/rides/{trip.TripId}/messages/read", new { lastMessageId = messageId });
            Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
            Assert.Equal("VALIDATION_FAILED", Str(await BodyAsync(response), "code"));
        }

        using var missingBody = await client.PostAsJsonAsync(
            $"/rides/{trip.TripId}/messages/read", new { });
        Assert.Equal(HttpStatusCode.BadRequest, missingBody.StatusCode);

        await using var db = new TripDbContext(Options);
        Assert.False(await db.ChatReads.AsNoTracking()
            .AnyAsync(x => x.TripId == trip.TripId));
    }

    [Fact]
    public async Task ReadAndUnread_AreLimitedToParticipants()
    {
        var rider = Rider();
        var driver = Driver();
        var trip = await SeedAsync(rider, driver, "IN_PROGRESS");
        using var sender = Client(rider);
        var message = await SendAsync(sender, trip.TripId, "hello");
        var messageId = message.GetProperty("id").GetGuid();

        using var otherRider = Client(Rider());
        using var otherDriver = Client(Driver(), "Driver");
        using var missing = Client(Rider());

        foreach (var client in new[] { otherRider, otherDriver })
        {
            using var read = await client.PostAsJsonAsync(
                $"/rides/{trip.TripId}/messages/read", new { lastMessageId = messageId });
            using var unread = await client.GetAsync($"/rides/{trip.TripId}/messages/unread");
            Assert.Equal(HttpStatusCode.NotFound, read.StatusCode);
            Assert.Equal(HttpStatusCode.NotFound, unread.StatusCode);
            Assert.Equal("TRIP_NOT_FOUND", Str(await BodyAsync(read), "code"));
            Assert.Equal("TRIP_NOT_FOUND", Str(await BodyAsync(unread), "code"));
        }

        using var missingRead = await missing.PostAsJsonAsync(
            $"/rides/{Guid.NewGuid()}/messages/read", new { lastMessageId = messageId });
        using var missingUnread = await missing.GetAsync(
            $"/rides/{Guid.NewGuid()}/messages/unread");
        Assert.Equal(HttpStatusCode.NotFound, missingRead.StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, missingUnread.StatusCode);
    }

    [Fact]
    public async Task MessagePage_ExposesOtherReadStateAndCallerUnreadCount()
    {
        var rider = Rider();
        var driver = Driver();
        var at = new DateTime(2026, 11, 27, 12, 0, 0, DateTimeKind.Utc);
        var seat = await SeedAsync(rider, driver, "IN_PROGRESS");
        TripChatMessage riderMessage;
        TripChatMessage driverMessage;
        await using (var db = new TripDbContext(Options))
        {
            riderMessage = Message(seat.TripId, rider, TripChatRoles.Rider, "r1", at);
            driverMessage = Message(
                seat.TripId, driver, TripChatRoles.Driver, "d1", at.AddSeconds(1));
            db.ChatMessages.AddRange(riderMessage, driverMessage);
            await db.SaveChangesAsync();
        }

        using var riderClient = Client(rider);
        using var driverClient = Client(driver, "Driver");

        using var before = await riderClient.GetAsync($"/rides/{seat.TripId}/messages");
        Assert.Equal(HttpStatusCode.OK, before.StatusCode);
        var beforeBody = await BodyAsync(before);
        Assert.Equal(JsonValueKind.Null,
            beforeBody.GetProperty("otherLastReadMessageId").ValueKind);
        Assert.Equal(JsonValueKind.Null, beforeBody.GetProperty("otherLastReadAt").ValueKind);
        Assert.Equal(1, beforeBody.GetProperty("unreadCount").GetInt32());

        using var driverRead = await driverClient.PostAsJsonAsync(
            $"/rides/{seat.TripId}/messages/read",
            new { lastMessageId = riderMessage.MessageId });
        Assert.Equal(HttpStatusCode.OK, driverRead.StatusCode);
        var driverReceipt = await BodyAsync(driverRead);
        Assert.Equal(riderMessage.MessageId,
            driverReceipt.GetProperty("lastReadMessageId").GetGuid());

        using var after = await riderClient.GetAsync($"/rides/{seat.TripId}/messages");
        var afterBody = await BodyAsync(after);
        Assert.Equal(riderMessage.MessageId,
            afterBody.GetProperty("otherLastReadMessageId").GetGuid());
        Assert.Equal(DateTimeKind.Utc,
            afterBody.GetProperty("otherLastReadAt").GetDateTime().Kind);
        Assert.Equal(1, afterBody.GetProperty("unreadCount").GetInt32());

        using var riderRead = await riderClient.PostAsJsonAsync(
            $"/rides/{seat.TripId}/messages/read",
            new { lastMessageId = driverMessage.MessageId });
        Assert.Equal(HttpStatusCode.OK, riderRead.StatusCode);

        using var driverPage = await driverClient.GetAsync($"/rides/{seat.TripId}/messages");
        var driverPageBody = await BodyAsync(driverPage);
        Assert.Equal(driverMessage.MessageId,
            driverPageBody.GetProperty("otherLastReadMessageId").GetGuid());
        Assert.Equal(0, driverPageBody.GetProperty("unreadCount").GetInt32());
    }

    [Fact]
    public async Task Unread_CountsOnlyOtherParticipantsNewerMessages()
    {
        var rider = Rider();
        var driver = Driver();
        var seat = await SeedAsync(rider, driver, "IN_PROGRESS");
        using var riderClient = Client(rider);
        using var driverClient = Client(driver, "Driver");

        using var empty = await riderClient.GetAsync($"/rides/{seat.TripId}/messages/unread");
        Assert.Equal(HttpStatusCode.OK, empty.StatusCode);
        var emptyBody = await BodyAsync(empty);
        Assert.Equal(0, emptyBody.GetProperty("unreadCount").GetInt32());
        Assert.Equal(JsonValueKind.Null, emptyBody.GetProperty("lastMessageId").ValueKind);

        await SendAsync(riderClient, seat.TripId, "r1");
        await SendAsync(riderClient, seat.TripId, "r2");
        var latest = await SendAsync(driverClient, seat.TripId, "d1");

        using var riderUnread = await riderClient.GetAsync(
            $"/rides/{seat.TripId}/messages/unread");
        var riderUnreadBody = await BodyAsync(riderUnread);
        Assert.Equal(1, riderUnreadBody.GetProperty("unreadCount").GetInt32());
        Assert.Equal(latest.GetProperty("id").GetGuid(),
            riderUnreadBody.GetProperty("lastMessageId").GetGuid());

        using var driverUnread = await driverClient.GetAsync(
            $"/rides/{seat.TripId}/messages/unread");
        var driverUnreadBody = await BodyAsync(driverUnread);
        Assert.Equal(2, driverUnreadBody.GetProperty("unreadCount").GetInt32());

        using var read = await riderClient.PostAsJsonAsync(
            $"/rides/{seat.TripId}/messages/read",
            new { lastMessageId = latest.GetProperty("id").GetGuid() });
        var readBody = await BodyAsync(read);
        Assert.Equal(0, readBody.GetProperty("unreadCount").GetInt32());

        using var afterRead = await riderClient.GetAsync(
            $"/rides/{seat.TripId}/messages/unread");
        Assert.Equal(0, (await BodyAsync(afterRead)).GetProperty("unreadCount").GetInt32());
    }

    [Fact]
    public async Task ClientMessageId_ReplaysOriginalAndRejectsDifferentBody()
    {
        var rider = Rider();
        var driver = Driver();
        var seat = await SeedAsync(rider, driver, "IN_PROGRESS");
        using var riderClient = Client(rider);
        using var driverClient = Client(driver, "Driver");

        var original = await SendAsync(riderClient, seat.TripId, "  hello  ", "  key-1  ");
        var originalId = original.GetProperty("id").GetGuid();
        Assert.Equal("hello", Str(original, "body"));

        using (var replay = await riderClient.PostAsJsonAsync(
            $"/rides/{seat.TripId}/messages",
            new { body = "hello", clientMessageId = "key-1" }))
        {
            Assert.Equal(HttpStatusCode.OK, replay.StatusCode);
            var replayBody = await BodyAsync(replay);
            Assert.Equal(originalId, replayBody.GetProperty("id").GetGuid());
        }

        using (var conflict = await riderClient.PostAsJsonAsync(
            $"/rides/{seat.TripId}/messages",
            new { body = "different", clientMessageId = "key-1" }))
        {
            Assert.Equal(HttpStatusCode.Conflict, conflict.StatusCode);
            Assert.Equal("CHAT_DUPLICATE_KEY", Str(await BodyAsync(conflict), "code"));
        }

        // The key is scoped by sender: the Driver may reuse the same value.
        using (var driverSend = await driverClient.PostAsJsonAsync(
            $"/rides/{seat.TripId}/messages",
            new { body = "hello", clientMessageId = "key-1" }))
        {
            Assert.Equal(HttpStatusCode.Created, driverSend.StatusCode);
        }

        // A new key with the same body is a distinct message.
        var second = await SendAsync(riderClient, seat.TripId, "hello", "key-2");
        Assert.NotEqual(originalId, second.GetProperty("id").GetGuid());

        await using var db = new TripDbContext(Options);
        Assert.Equal(1, await db.ChatMessages.AsNoTracking().CountAsync(
            x => x.TripId == seat.TripId &&
                 x.SenderId == rider &&
                 x.ClientMessageId == "key-1"));
        Assert.Equal("key-1", await db.ChatMessages.AsNoTracking()
            .Where(x => x.MessageId == originalId)
            .Select(x => x.ClientMessageId)
            .SingleAsync());
    }

    [Fact]
    public async Task ClientMessageId_ValidationAndAbsentValues()
    {
        var rider = Rider();
        var driver = Driver();
        var seat = await SeedAsync(rider, driver, "IN_PROGRESS");
        using var client = Client(rider);
        using var tooLong = await client.PostAsJsonAsync(
            $"/rides/{seat.TripId}/messages",
            new { body = "hello", clientMessageId = new string('k', 65) });
        Assert.Equal(HttpStatusCode.BadRequest, tooLong.StatusCode);
        Assert.Equal("VALIDATION_FAILED", Str(await BodyAsync(tooLong), "code"));

        var first = await SendAsync(client, seat.TripId, "same body", "   ");
        var second = await SendAsync(client, seat.TripId, "same body");
        Assert.NotEqual(
            first.GetProperty("id").GetGuid(),
            second.GetProperty("id").GetGuid());

        var boundary = await SendAsync(
            client, seat.TripId, "boundary", new string('k', 64));
        Assert.Equal("boundary", Str(boundary, "body"));
    }

    [Fact]
    public async Task TerminalTrip_ClosesReadAndUnread_ButMessageGatesStayStable()
    {
        var rider = Rider();
        var driver = Driver();
        var at = new DateTime(2026, 11, 27, 12, 0, 0, DateTimeKind.Utc);
        var seat = await SeedAsync(rider, driver, "COMPLETED");
        await using (var db = new TripDbContext(Options))
        {
            var historyMessage = Message(
                seat.TripId, rider, TripChatRoles.Rider, "history", at);
            db.ChatMessages.Add(historyMessage);
            await db.SaveChangesAsync();
        }

        using var client = Client(rider);

        using var read = await client.PostAsJsonAsync(
            $"/rides/{seat.TripId}/messages/read",
            new { lastMessageId = Guid.NewGuid() });
        using var unread = await client.GetAsync($"/rides/{seat.TripId}/messages/unread");
        using var history = await client.GetAsync($"/rides/{seat.TripId}/messages");

        Assert.Equal(HttpStatusCode.Conflict, read.StatusCode);
        Assert.Equal("CHAT_CLOSED", Str(await BodyAsync(read), "code"));
        Assert.Equal(HttpStatusCode.Conflict, unread.StatusCode);
        Assert.Equal("CHAT_CLOSED", Str(await BodyAsync(unread), "code"));
        Assert.Equal(HttpStatusCode.Conflict, history.StatusCode);
        Assert.Equal("CHAT_CLOSED", Str(await BodyAsync(history), "code"));
    }

    [Fact]
    public async Task NewEndpoints_RequireAuthenticationAndRole()
    {
        var rider = Rider();
        var driver = Driver();
        var seat = await SeedAsync(rider, driver, "IN_PROGRESS");
        using var anonymous = Client(null, null);
        using var noRole = Client("receipts-no-role", null);

        using var unauthRead = await anonymous.PostAsJsonAsync(
            $"/rides/{seat.TripId}/messages/read",
            new { lastMessageId = Guid.NewGuid() });
        using var unauthUnread = await anonymous.GetAsync(
            $"/rides/{seat.TripId}/messages/unread");
        Assert.Equal(HttpStatusCode.Unauthorized, unauthRead.StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized, unauthUnread.StatusCode);

        using var forbiddenRead = await noRole.PostAsJsonAsync(
            $"/rides/{seat.TripId}/messages/read",
            new { lastMessageId = Guid.NewGuid() });
        using var forbiddenUnread = await noRole.GetAsync(
            $"/rides/{seat.TripId}/messages/unread");
        Assert.Equal(HttpStatusCode.Forbidden, forbiddenRead.StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, forbiddenUnread.StatusCode);
    }
}
