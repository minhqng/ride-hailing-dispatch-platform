using Trip.Application;
using Trip.Domain;
using Xunit;

namespace Trip.Tests.Chat;

// No-database policy proofs for Trip chat: body normalization, open-state
// vocabulary and the process-local flood guard. HTTP ownership/persistence
// proofs live in Integration/TripChatApiTests (requires Docker/PostgreSQL).
public sealed class TripChatPolicyTests
{
    [Theory]
    [InlineData("DRIVER_RESERVED", true)]
    [InlineData("DRIVER_ACCEPTED", true)]
    [InlineData("DRIVER_ARRIVED", true)]
    [InlineData("READY_TO_START", true)]
    [InlineData("IN_PROGRESS", true)]
    [InlineData("MATCHING", false)]
    [InlineData("RECOVERING", false)]
    [InlineData("COMPLETED", false)]
    [InlineData("CANCELLED", false)]
    [InlineData("MATCH_FAILED", false)]
    public void ChatIsOpen_OnlyForAssignedOrInProgressStates(string canonicalState, bool expected)
    {
        var state = TripStateRules.ParseCanonicalName(canonicalState);
        Assert.Equal(expected, TripStateRules.IsChatOpen(state));
    }

    [Fact]
    public void Body_IsTrimmed()
    {
        Assert.True(TripChatRules.TryNormalizeBody("  hello driver  ", out var body));
        Assert.Equal("hello driver", body);
    }

    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("   ")]
    public void Body_EmptyOrWhitespace_IsRejected(string? raw)
    {
        Assert.False(TripChatRules.TryNormalizeBody(raw, out _));
    }

    [Fact]
    public void Body_LengthBoundary_IsOneToFiveHundred()
    {
        Assert.True(TripChatRules.TryNormalizeBody(new string('a', 500), out _));
        Assert.False(TripChatRules.TryNormalizeBody(new string('a', 501), out _));
    }

    [Theory]
    [InlineData("line\nbreak")]
    [InlineData("tab\there")]
    [InlineData("bell\u0007")]
    [InlineData("nul\u0000")]
    public void Body_ControlCharacters_AreRejected(string raw)
    {
        Assert.False(TripChatRules.TryNormalizeBody(raw, out _));
    }

    [Fact]
    public void RateLimiter_AllowsTwentyPerRollingMinute()
    {
        var limiter = new TripChatRateLimiter();
        var tripId = Guid.NewGuid();
        var now = new DateTime(2026, 11, 27, 12, 0, 0, DateTimeKind.Utc);

        for (var i = 0; i < TripChatRules.MaxMessagesPerMinute; i++)
        {
            Assert.True(limiter.TryAcquire(tripId, "rider-1", now.AddSeconds(i)));
        }

        Assert.False(limiter.TryAcquire(tripId, "rider-1", now.AddSeconds(20)));
        // The first send falls out of the window, so one slot opens again.
        Assert.True(limiter.TryAcquire(tripId, "rider-1", now.AddSeconds(61)));
    }

    [Fact]
    public void RateLimiter_IsScopedByTripAndSender()    {
        var limiter = new TripChatRateLimiter();
        var trip = Guid.NewGuid();
        var otherTrip = Guid.NewGuid();
        var now = new DateTime(2026, 11, 27, 12, 0, 0, DateTimeKind.Utc);

        for (var i = 0; i < TripChatRules.MaxMessagesPerMinute; i++)
        {
            Assert.True(limiter.TryAcquire(trip, "rider-1", now));
        }

        Assert.False(limiter.TryAcquire(trip, "rider-1", now));
        Assert.True(limiter.TryAcquire(trip, "driver-1", now));
        Assert.True(limiter.TryAcquire(otherTrip, "rider-1", now));
    }

    [Fact]
    public void ClientMessageId_IsTrimmedAndOptional()
    {
        Assert.True(TripChatRules.TryNormalizeClientMessageId(null, out var absent));
        Assert.Null(absent);

        Assert.True(TripChatRules.TryNormalizeClientMessageId("   ", out var blank));
        Assert.Null(blank);

        Assert.True(TripChatRules.TryNormalizeClientMessageId("  key-1  ", out var key));
        Assert.Equal("key-1", key);
    }

    [Fact]
    public void ClientMessageId_LengthBoundary_IsSixtyFour()
    {
        Assert.True(TripChatRules.TryNormalizeClientMessageId(new string('k', 64), out _));
        Assert.False(TripChatRules.TryNormalizeClientMessageId(new string('k', 65), out _));
    }
}
