extern alias DriverSvc;
extern alias TripSvc;

using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;
using DriverPayload = DriverSvc::Driver.Messaging.DriverTransitionPayload;
using TripContext = TripSvc::Trip.Infrastructure.Persistence.TripDbContext;
using TripHandler = TripSvc::Trip.Messaging.TripMessageHandler;

namespace DriverMatching.Integration;

/// <summary>Actual current-main handler validation only, without broker or consumer activation.</summary>
public sealed class OutboxConsumerGateTests
{
    [Theory]
    [InlineData("DriverReservationReleased", 4)]
    [InlineData("DriverAvailable", null)]
    [InlineData("DriverOffline", null)]
    [InlineData("MatchingFailed", 4)]
    [InlineData("DriverReserved", null)]
    public async Task ActualTripHandlerRejectsUnapprovedEventNamesOrAbsentRoundBeforeDatabaseAccess(string type, int? round)
    {
        var payload = new DriverPayload("gate-driver", Guid.NewGuid(), Guid.NewGuid(), round);
        var envelope = new MessageEnvelopeV1<DriverPayload>(Guid.NewGuid(), type, 1,
            DateTimeOffset.UtcNow, "source-correlation", "source-command", "gate-driver", 8, payload);
        envelope.Validate();
        var decoded = JsonSerializer.Deserialize<MessageEnvelopeV1<JsonElement>>(JsonSerializer.Serialize(envelope))!;
        var handler = new TripHandler(new DbContextOptionsBuilder<TripContext>().Options);
        var failure = await Assert.ThrowsAsync<MessageHandlingException>(() => handler.HandleAsync(decoded, default));
        Assert.Equal(FailureClass.PermanentSchema, failure.Failure);
    }
}
