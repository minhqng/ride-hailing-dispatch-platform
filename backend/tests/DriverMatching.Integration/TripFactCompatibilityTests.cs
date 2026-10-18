using System.Text.Json;
using RideHailing.Messaging;

namespace DriverMatching.Integration;

public sealed class TripFactCompatibilityTests
{
    // Source-bound consumer DTO shape from A PR #38 at
    // 3d6bc8f852a4957f62da6e542d61fa1c87a0cd60, TripMessageHandler.cs.
    // This is a test-only compatibility probe, not an imported Trip consumer.
    private sealed record TripIntegrationFact(Guid TripId, int? MatchingRound = null,
        string? DriverId = null, Guid? ReservationId = null, string? Stage = null,
        string? Status = null, string? OperationKey = null);

    [Theory]
    [InlineData("DriverReserved")]
    [InlineData("DriverReleased")]
    [InlineData("MatchingProgressed")]
    public void SharedEnvelopeAndProposedTripConsumer_PreserveOwnershipAndLineage(string type)
    {
        var trip = Guid.Parse("09af17e0-4c96-473f-87c6-a12bfca939df");
        var reservation = Guid.Parse("be8476b1-a706-4775-9a36-8ffd18afc2da");
        var fact = new TripIntegrationFact(trip, 7, "compat-driver", reservation,
            type == "MatchingProgressed" ? "S0" : null, type == "MatchingProgressed" ? "UNKNOWN" : null);
        var source = type == "MatchingProgressed" ? trip.ToString("D") : fact.DriverId!;
        var envelope = new MessageEnvelopeV1<TripIntegrationFact>(
            Guid.NewGuid(), type, 1, DateTimeOffset.Parse("2026-10-18T00:00:00Z"), "compatibility-only", null, source, 9, fact);
        envelope.Validate();
        var json = JsonSerializer.Serialize(envelope, new JsonSerializerOptions(JsonSerializerDefaults.Web));
        var decoded = JsonSerializer.Deserialize<MessageEnvelopeV1<JsonElement>>(json)!;
        decoded.Validate();
        var consumed = decoded.Payload.Deserialize<TripIntegrationFact>(new JsonSerializerOptions(JsonSerializerDefaults.Web))!;
        Assert.Equal(fact, consumed);
        Assert.Equal(source, decoded.AggregateId);
        Assert.Equal(9L, decoded.AggregateVersion);
        Assert.Equal(7, consumed.MatchingRound);
        Assert.Equal(reservation, consumed.ReservationId);
        // Driver source version is independent of Matching round/Trip version.
        Assert.NotEqual(consumed.MatchingRound, decoded.AggregateVersion);
        if (type == "MatchingProgressed")
        {
            Assert.Equal("S0", consumed.Stage);
            Assert.Equal("UNKNOWN", consumed.Status);
        }
        else Assert.Equal(consumed.DriverId, decoded.AggregateId);
    }
}
