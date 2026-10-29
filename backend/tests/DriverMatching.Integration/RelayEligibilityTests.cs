extern alias DriverSvc;
extern alias MatchingSvc;

using System.Text.Json;
using System.Text.Json.Nodes;
using RideHailing.Messaging;
using D = DriverSvc::Driver.Infrastructure.Persistence;
using DM = DriverSvc::Driver.Messaging;
using M = MatchingSvc::Matching.Infrastructure.Persistence;
using MM = MatchingSvc::Matching.Messaging;

namespace DriverMatching.Integration;

public sealed class RelayEligibilityTests
{
    [Theory]
    [InlineData("malformed")]
    [InlineData("null-correlation")]
    [InlineData("null-round")]
    [InlineData("aggregate-id")]
    [InlineData("aggregate-version")]
    [InlineData("payload-driver")]
    [InlineData("payload-reservation")]
    [InlineData("source-message")]
    [InlineData("schema")]
    [InlineData("unknown-envelope-field")]
    [InlineData("duplicate-field")]
    public void DriverRejectsInvalidOriginalEnvelopeOrMetadata(string mutation)
    {
        var id = Guid.NewGuid(); var trip = Guid.NewGuid(); var reservation = Guid.NewGuid();
        var occurred = DateTimeOffset.UtcNow;
        var envelope = new MessageEnvelopeV1<DM.DriverTransitionPayload>(id, "DriverReserved", 1, occurred,
            "source-correlation", null, "driver", 8, new("driver", trip, reservation, 4));
        var node = JsonNode.Parse(JsonSerializer.Serialize(envelope))!;
        switch (mutation)
        {
            case "null-correlation": node["correlationId"] = null; break;
            case "null-round": node["payload"]!["matchingRound"] = null; break;
            case "aggregate-id": node["aggregateId"] = "another-driver"; break;
            case "aggregate-version": node["aggregateVersion"] = 9; break;
            case "payload-driver": node["payload"]!["driverId"] = "another-driver"; break;
            case "payload-reservation": node["payload"]!["reservationId"] = Guid.NewGuid(); break;
            case "source-message": node["messageId"] = Guid.NewGuid(); break;
            case "schema": node["schemaVersion"] = 2; break;
            case "unknown-envelope-field": node["unapproved"] = "value"; break;
        }
        var json = mutation == "malformed" ? "{" : node.ToJsonString();
        if (mutation == "duplicate-field") json = json.Insert(1, "\"messageType\":\"DriverOffline\",");
        var row = new D.DriverOutboxRecord { MessageId = id, DriverId = "driver", AggregateVersion = 8,
            MessageType = "DriverReserved", OccurredAt = occurred.UtcDateTime, CorrelationId = "source-correlation",
            TripId = trip, ReservationId = reservation, MatchingRound = 4, EnvelopeJson = json };
        Assert.Null(DM.DriverRelayEligibility.Read(row, DM.DriverRelayEligibility.OwnedEvents));
    }

    [Fact]
    public void MatchingProgressEnvelopeIsEligibleWithItsOwnRoutingKey()
    {
        var id = Guid.NewGuid(); var trip = Guid.NewGuid(); var occurred = DateTimeOffset.UtcNow;
        var message = new MessageEnvelopeV1<MatchingSvc::Matching.Application.MatchingProgressed>(id,
            "MatchingProgressed", 1, occurred, "source", "cause", trip.ToString("D"), 3,
            new(trip, 2, "S1", "OPEN", 3));
        var row = new M.MatchingOutboxRecord
        {
            MessageId = id, TripId = trip, MatchingRound = 2, MessageType = "MatchingProgressed",
            CreatedAt = occurred.UtcDateTime, EnvelopeJson = JsonSerializer.Serialize(message)
        };
        Assert.NotNull(MM.MatchingRelayEligibility.Read(row, MM.MatchingRelayEligibility.OwnedEvents));
        Assert.Equal("matching.progressed", MM.MatchingRelayEligibility.RoutingKey("MatchingProgressed"));
        Assert.Equal("matching.failed", MM.MatchingRelayEligibility.RoutingKey("MatchingFailed"));
        Assert.Null(MM.MatchingRelayEligibility.RoutingKey("Other"));
    }

    [Theory]
    [InlineData("trip")]
    [InlineData("round")]
    [InlineData("stage")]
    [InlineData("status")]
    [InlineData("version")]
    [InlineData("camel-payload")]
    [InlineData("malformed")]
    public void MatchingRejectsIncorrectProgressEnvelopeWithoutReconstructingState(string mutation)
    {
        var id = Guid.NewGuid(); var trip = Guid.NewGuid(); var occurred = DateTimeOffset.UtcNow;
        var message = new MessageEnvelopeV1<MatchingSvc::Matching.Application.MatchingProgressed>(id,
            "MatchingProgressed", 1, occurred, "source", "cause", trip.ToString("D"), 3,
            new(trip, 2, "S1", "OPEN", 3));
        var json = JsonNode.Parse(JsonSerializer.Serialize(message))!;
        switch (mutation)
        {
            case "trip": json["payload"]!["TripId"] = Guid.NewGuid(); break;
            case "round": json["payload"]!["MatchingRound"] = 3; break;
            case "stage": json["payload"]!["Stage"] = "S3"; break;
            case "status": json["payload"]!["Status"] = "DONE"; break;
            case "version": json["payload"]!["WorkflowVersion"] = 9; break;
            case "camel-payload": json["payload"]!["tripId"] = trip; json["payload"]!.AsObject().Remove("TripId"); break;
        }
        var row = new M.MatchingOutboxRecord { MessageId = id, TripId = trip, MatchingRound = 2,
            MessageType = "MatchingProgressed", CreatedAt = occurred.UtcDateTime,
            EnvelopeJson = mutation == "malformed" ? "{" : json.ToJsonString() };
        Assert.Null(MM.MatchingRelayEligibility.Read(row, MM.MatchingRelayEligibility.OwnedEvents));
    }

    [Theory]
    [InlineData("trip")]
    [InlineData("round")]
    [InlineData("result")]
    [InlineData("version")]
    [InlineData("camel-payload")]
    [InlineData("malformed")]
    [InlineData("correlation")]
    public void MatchingRejectsIncorrectTerminalEnvelopeWithoutReconstructingState(string mutation)
    {
        var id = Guid.NewGuid(); var trip = Guid.NewGuid(); var occurred = DateTimeOffset.UtcNow;
        var message = new MessageEnvelopeV1<MatchingSvc::Matching.Application.MatchingFailed>(id, "MatchingFailed", 1,
            occurred, "source", null, trip.ToString("D"), 4, new(trip, 2, id, 4));
        var json = JsonNode.Parse(JsonSerializer.Serialize(message))!;
        switch (mutation)
        {
            case "trip": json["payload"]!["TripId"] = Guid.NewGuid(); break;
            case "round": json["payload"]!["MatchingRound"] = 3; break;
            case "result": json["payload"]!["ResultIdentity"] = Guid.NewGuid(); break;
            case "version": json["payload"]!["WorkflowVersion"] = 9; break;
            case "camel-payload": json["payload"]!["tripId"] = trip; json["payload"]!.AsObject().Remove("TripId"); break;
            case "correlation": json["correlationId"] = null; break;
        }
        var row = new M.MatchingOutboxRecord { MessageId = id, TripId = trip, MatchingRound = 2,
            CreatedAt = occurred.UtcDateTime, EnvelopeJson = mutation == "malformed" ? "{" : json.ToJsonString() };
        Assert.Null(MM.MatchingRelayEligibility.Read(row, MM.MatchingRelayEligibility.OwnedEvents));
    }
}
