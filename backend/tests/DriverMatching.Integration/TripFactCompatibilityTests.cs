extern alias DriverSvc;
extern alias MatchingSvc;
extern alias TripSvc;

using System.Text.Json;
using RideHailing.Messaging;

namespace DriverMatching.Integration;

// Compile-time bridge between the real B-W09 producer records and the real
// Trip consumer DTO. Producer envelopes are serialized exactly as the outbox
// stores them (System.Text.Json defaults); Trip reads them with Web options.
public sealed class TripFactCompatibilityTests
{
    private static readonly JsonSerializerOptions Wire = new();

    [Theory]
    [InlineData("DriverReserved")]
    [InlineData("DriverReservationReleased")]
    public void Driver_outbox_payload_binds_to_Trip_consumer(string type)
    {
        var tripId = Guid.NewGuid();
        var driverId = "compat-driver";
        var reservationId = Guid.NewGuid();
        var payload = new DriverSvc::Driver.Messaging.DriverTransitionPayload(
            driverId, tripId, reservationId, 7,
            type == "DriverReservationReleased" ? "rejected" : null);
        var envelope = new MessageEnvelopeV1<DriverSvc::Driver.Messaging.DriverTransitionPayload>(
            Guid.NewGuid(), type, 1, DateTimeOffset.Parse("2026-10-18T00:00:00Z"),
            "compat-flow", "compat-cause", driverId, 9, payload);

        var consumed = Consume(envelope);

        Assert.Equal(tripId, consumed.TripId);
        Assert.Equal(7, consumed.MatchingRound);
        Assert.Equal(driverId, consumed.DriverId);
        Assert.Equal(reservationId, consumed.ReservationId);
        Assert.Null(consumed.ResultIdentity);
    }

    [Fact]
    public void MatchingFailed_outbox_payload_binds_to_Trip_consumer()
    {
        var tripId = Guid.NewGuid();
        var resultId = Guid.NewGuid();
        var payload = new MatchingSvc::Matching.Application.MatchingFailed(tripId, 7, resultId, 11);
        var envelope = new MessageEnvelopeV1<MatchingSvc::Matching.Application.MatchingFailed>(
            resultId, "MatchingFailed", 1, DateTimeOffset.Parse("2026-10-18T00:00:00Z"),
            "compat-flow", "compat-cause", tripId.ToString("D"), 11, payload);

        var consumed = Consume(envelope);

        Assert.Equal(tripId, consumed.TripId);
        Assert.Equal(7, consumed.MatchingRound);
        Assert.Equal(resultId, consumed.ResultIdentity);
        Assert.Equal(resultId, envelope.MessageId);
        Assert.Equal(11, consumed.WorkflowVersion);
        Assert.Equal(envelope.AggregateVersion, consumed.WorkflowVersion);
        Assert.Null(consumed.DriverId);
        Assert.Null(consumed.ReservationId);
    }

    [Fact]
    public void MatchingProgressed_outbox_payload_binds_to_Trip_consumer()
    {
        var tripId = Guid.NewGuid();
        var payload = new MatchingSvc::Matching.Application.MatchingProgressed(tripId, 7, "S1", "OPEN", 11);
        var envelope = new MessageEnvelopeV1<MatchingSvc::Matching.Application.MatchingProgressed>(
            Guid.NewGuid(), "MatchingProgressed", 1, DateTimeOffset.Parse("2026-10-18T00:00:00Z"),
            "compat-flow", "compat-cause", tripId.ToString("D"), 11, payload);

        var consumed = Consume(envelope);

        Assert.Equal(tripId, consumed.TripId);
        Assert.Equal(7, consumed.MatchingRound);
        Assert.Equal("S1", consumed.Stage);
        Assert.Equal("OPEN", consumed.Status);
    }

    private static TripSvc::Trip.Messaging.TripIntegrationFact Consume<T>(MessageEnvelopeV1<T> envelope)
    {
        envelope.Validate();
        var json = JsonSerializer.Serialize(envelope, Wire);
        var decoded = JsonSerializer.Deserialize<MessageEnvelopeV1<JsonElement>>(json,
            new JsonSerializerOptions(JsonSerializerDefaults.Web))!;
        decoded.Validate();
        return decoded.Payload.Deserialize<TripSvc::Trip.Messaging.TripIntegrationFact>(
            new JsonSerializerOptions(JsonSerializerDefaults.Web))!;
    }
}
