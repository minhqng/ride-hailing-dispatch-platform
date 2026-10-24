using Matching.Application;

namespace Matching.Tests;

public sealed class ReservationEvidenceTests
{
    [Theory]
    [InlineData("exact", AttemptExecutionKind.Rejected)]
    [InlineData("driver", AttemptExecutionKind.InvariantError)]
    [InlineData("trip", AttemptExecutionKind.InvariantError)]
    [InlineData("reservation", AttemptExecutionKind.InvariantError)]
    [InlineData("version", AttemptExecutionKind.InvariantError)]
    [InlineData("reason", AttemptExecutionKind.InvariantError)]
    public void DurableRejection_RequiresEveryImmutableBinding(string changed, AttemptExecutionKind expected)
    {
        var driver = changed == "driver" ? "other" : Identity.DriverId;
        var trip = changed == "trip" ? Guid.NewGuid() : Identity.TripId;
        var reservation = changed == "reservation" ? Guid.NewGuid() : Identity.ReservationId;
        var version = changed == "version" ? 8 : Identity.ObservedDriverVersion;
        var reason = changed == "reason" ? "" : "not-found";
        var reserve = ReservationEvidence.Reserve(Identity,
            new ReservationReserveReply.DefinitivelyRejected(driver, trip, reservation, version, reason));
        var query = ReservationEvidence.Query(Identity,
            new ReservationQueryReply.DefinitivelyRejected(driver, trip, reservation, version, reason));
        Assert.Equal(expected, reserve.Kind);
        Assert.Equal(expected, query.Kind);
        Assert.Equal(changed == "exact" ? "REJECTED" : null, reserve.TerminalStatus);
        Assert.Equal(reserve.TerminalStatus, query.TerminalStatus);
    }

    private static readonly ClaimedAttempt Identity = new(Guid.Parse("435443b7-fdb9-4263-9b64-07afdeee43bd"),
        7, 0, "driver", Guid.Parse("9963fe32-4a31-48f8-bf8e-4f16db0951a4"), 3);

    [Theory]
    [InlineData("different-reservation", AttemptExecutionKind.Unresolved)]
    [InlineData("already-consumed", AttemptExecutionKind.Unresolved)]
    [InlineData("contradictory-trip-binding", AttemptExecutionKind.InvariantError)]
    [InlineData("reservation-identity-unique", AttemptExecutionKind.InvariantError)]
    [InlineData("active-trip-owned", AttemptExecutionKind.InvariantError)]
    [InlineData("future-unknown-token", AttemptExecutionKind.InvariantError)]
    public void ConflictTokens_PreserveDistinctSafetyMeaning(string reason, AttemptExecutionKind expected)
    {
        var evidence = ReservationEvidence.Reserve(Identity, new ReservationReserveReply.DifferentReservationConflict(reason));
        Assert.Equal(expected, evidence.Kind);
        Assert.Null(evidence.TerminalStatus);
        Assert.Contains(reason, evidence.Reason);
    }

    [Fact]
    public void NegativeAndInvalidReplies_CannotAuthorizeNextCandidate()
    {
        ReservationReserveReply[] replies = [new ReservationReserveReply.VersionConflict(5),
            new ReservationReserveReply.NotAvailable("ON_TRIP"), new ReservationReserveReply.NotFound(),
            new ReservationReserveReply.ValidationFailure("invalid"), new ReservationReserveReply.DependencyUnavailable("unavailable")];
        foreach (var reply in replies)
            Assert.Null(ReservationEvidence.Reserve(Identity, reply).TerminalStatus);
        Assert.Equal(AttemptExecutionKind.ValidationFailure,
            ReservationEvidence.Query(Identity, new ReservationQueryReply.ValidationFailure("invalid")).Kind);
    }

    [Theory]
    [InlineData("exact", AttemptExecutionKind.Unresolved)]
    [InlineData("driver", AttemptExecutionKind.InvariantError)]
    [InlineData("trip", AttemptExecutionKind.InvariantError)]
    [InlineData("reservation", AttemptExecutionKind.InvariantError)]
    [InlineData("timestamp", AttemptExecutionKind.InvariantError)]
    public void HistoricalCompletion_IsNotAReleaseAndPreservesExactBinding(string altered, AttemptExecutionKind expected)
    {
        var driver = altered == "driver" ? "other" : Identity.DriverId;
        var trip = altered == "trip" ? Guid.NewGuid() : Identity.TripId;
        var reservation = altered == "reservation" ? Guid.NewGuid() : Identity.ReservationId;
        var completedAt = altered == "timestamp" ? default : new DateTime(2026, 10, 24, 0, 0, 0, DateTimeKind.Utc);
        var evidence = ReservationEvidence.Query(Identity,
            new ReservationQueryReply.HistoricallyCompleted(driver, trip, reservation, completedAt));
        Assert.Equal(expected, evidence.Kind);
        Assert.Null(evidence.TerminalStatus);
        if (expected == AttemptExecutionKind.Unresolved) Assert.Contains("not-a-release", evidence.Reason);
    }

    [Theory]
    [InlineData("driver")]
    [InlineData("trip")]
    [InlineData("reservation")]
    [InlineData("version")]
    public void EverySuccessfulBindingComponent_IsValidated(string altered)
    {
        var driver = altered == "driver" ? "DRIVER" : Identity.DriverId;
        var trip = altered == "trip" ? Guid.NewGuid() : Identity.TripId;
        var reservation = altered == "reservation" ? Guid.NewGuid() : Identity.ReservationId;
        var version = altered == "version" ? Identity.ObservedDriverVersion : 4;
        Assert.Equal(AttemptExecutionKind.InvariantError, ReservationEvidence.Reserve(Identity,
            new ReservationReserveReply.ReplaySuccess(driver, trip, reservation, version)).Kind);
        Assert.Equal(AttemptExecutionKind.InvariantError, ReservationEvidence.Query(Identity,
            new ReservationQueryReply.CurrentlyOwned(driver, trip, reservation, version)).Kind);
    }
}
