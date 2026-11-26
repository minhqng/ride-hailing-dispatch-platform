using System.Text.Json;
using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;

namespace Driver.Tests;

// Pure mapping/validation proofs for the read-only Accept operation query.
// The PostgreSQL advisory-lock race proof lives with the Docker-backed suites.
public sealed class QueryDriverOperationsTests
{
    private static DriverRuntimeCommand Command(Guid operationId, string driverId, Guid reservationId, Guid tripId) =>
        new(operationId, tripId, driverId, reservationId, 4, 8, "corr-query", 1);

    [Fact]
    public void MissingRow_IsNotFound()
    {
        var id = Guid.NewGuid();
        var item = QueryDriverOperationsService.MapResult(id, "driver-a", null);
        Assert.NotNull(item);
        Assert.Equal("NotFound", item!.Outcome);
        Assert.Equal(id, item.OperationId);
    }

    [Fact]
    public void ForeignRow_IsNotOwnedWithoutDisclosure()
    {
        var id = Guid.NewGuid();
        var row = new QueryDriverOperationsService.DriverOperationRow(
            id, "driver-b", Guid.NewGuid(), "{}", 9);
        var item = QueryDriverOperationsService.MapResult(id, "driver-a", row);
        Assert.NotNull(item);
        Assert.Equal("NotOwned", item!.Outcome);
        Assert.Null(item.TripId);
        Assert.Null(item.ReservationId);
        Assert.Null(item.CorrelationId);
    }

    [Fact]
    public void OwnedCommittedRow_ReturnsOriginalCommandFieldsAndVersion()
    {
        var id = Guid.NewGuid();
        var trip = Guid.NewGuid();
        var reservation = Guid.NewGuid();
        var json = JsonSerializer.Serialize(Command(id, "driver-a", reservation, trip));
        var row = new QueryDriverOperationsService.DriverOperationRow(id, "driver-a", reservation, json, 9);
        var item = QueryDriverOperationsService.MapResult(id, "driver-a", row);
        Assert.NotNull(item);
        Assert.Equal("Committed", item!.Outcome);
        Assert.Equal(trip, item.TripId);
        Assert.Equal(reservation, item.ReservationId);
        Assert.Equal(4, item.MatchingRound);
        Assert.Equal(8, item.ExpectedVersion);
        Assert.Equal("corr-query", item.CorrelationId);
        Assert.Equal(9, item.Version);
    }

    [Theory]
    [InlineData("not-json")]
    [InlineData("null")]
    public void UnreadableCommand_IsNeverFabricatedAsNotFound(string json)
    {
        var id = Guid.NewGuid();
        var row = new QueryDriverOperationsService.DriverOperationRow(id, "driver-a", Guid.NewGuid(), json, 9);
        Assert.Null(QueryDriverOperationsService.MapResult(id, "driver-a", row));
    }

    [Fact]
    public void InconsistentCommandIdentity_IsUnreadable()
    {
        var id = Guid.NewGuid();
        var json = JsonSerializer.Serialize(Command(Guid.NewGuid(), "driver-a", Guid.NewGuid(), Guid.NewGuid()));
        var row = new QueryDriverOperationsService.DriverOperationRow(id, "driver-a", Guid.NewGuid(), json, 9);
        Assert.Null(QueryDriverOperationsService.MapResult(id, "driver-a", row));
    }

    [Fact]
    public async Task InvalidRequests_FailValidationBeforeAnyDatabaseUse()
    {
        var options = new DbContextOptionsBuilder<DriverDbContext>().Options;
        var service = new QueryDriverOperationsService(options);
        var id = Guid.NewGuid();

        var blankDriver = await service.QueryAsync(new DriverOperationsQueryRequest(new[] { id }, " "));
        var empty = await service.QueryAsync(new DriverOperationsQueryRequest(Array.Empty<Guid>(), "driver-a"));
        var tooMany = await service.QueryAsync(new DriverOperationsQueryRequest(
            Enumerable.Range(0, QueryDriverOperationsService.MaxOperationIds + 1).Select(_ => Guid.NewGuid()).ToArray(),
            "driver-a"));
        var duplicate = await service.QueryAsync(new DriverOperationsQueryRequest(new[] { id, id }, "driver-a"));
        var emptyId = await service.QueryAsync(new DriverOperationsQueryRequest(new[] { Guid.Empty }, "driver-a"));

        Assert.IsType<QueryDriverOperationsOutcome.ValidationFailure>(blankDriver);
        Assert.IsType<QueryDriverOperationsOutcome.ValidationFailure>(empty);
        Assert.IsType<QueryDriverOperationsOutcome.ValidationFailure>(tooMany);
        Assert.IsType<QueryDriverOperationsOutcome.ValidationFailure>(duplicate);
        Assert.IsType<QueryDriverOperationsOutcome.ValidationFailure>(emptyId);
    }
}
