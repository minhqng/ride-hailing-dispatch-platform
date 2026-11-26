using System.Data;
using System.Text.Json;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;

namespace Driver.Application;

/// <summary>
/// Read-only query for one Driver's own committed Accept runtime operations.
/// It never replays or mutates a command.
///
/// Conclusiveness: Accept serializes on
/// <c>pg_advisory_xact_lock(hashtextextended(operationId::text, 0))</c>.
/// This query acquires the same lock for every requested id (sorted, so
/// concurrent queries cannot deadlock) before reading
/// <c>driver_runtime_operations</c>. Under READ COMMITTED, a NotFound answer
/// therefore cannot race an in-flight Accept that later commits: the query
/// waits for that commit and observes the row, or the Accept rolled back
/// before the query read.
/// </summary>
public sealed class QueryDriverOperationsService
{
    public const int MaxOperationIds = 32;

    private readonly DbContextOptions<DriverDbContext> _dbOptions;

    public QueryDriverOperationsService(DbContextOptions<DriverDbContext> dbOptions)
    {
        _dbOptions = dbOptions ?? throw new ArgumentNullException(nameof(dbOptions));
    }

    internal sealed record DriverOperationRow(
        Guid OperationId, string DriverId, Guid ReservationId, string CommandJson, int Version);

    public async Task<QueryDriverOperationsOutcome> QueryAsync(
        DriverOperationsQueryRequest request,
        CancellationToken ct = default)
    {
        if (request is null) throw new ArgumentNullException(nameof(request));
        if (string.IsNullOrWhiteSpace(request.DriverId) || request.DriverId.Length > 128)
            return new QueryDriverOperationsOutcome.ValidationFailure("driverId must be non-blank.");
        if (request.OperationIds is null ||
            request.OperationIds.Count is < 1 or > MaxOperationIds)
            return new QueryDriverOperationsOutcome.ValidationFailure(
                $"operationIds must contain 1..{MaxOperationIds} entries.");

        var ids = request.OperationIds.ToArray();
        if (ids.Any(x => x == Guid.Empty))
            return new QueryDriverOperationsOutcome.ValidationFailure("operationId must be non-empty.");
        if (ids.Distinct().Count() != ids.Length)
            return new QueryDriverOperationsOutcome.ValidationFailure("operationIds must be distinct.");

        ct.ThrowIfCancellationRequested();

        try
        {
            await using var db = new DriverDbContext(_dbOptions);
            await using var tx = await db.Database
                .BeginTransactionAsync(IsolationLevel.ReadCommitted, ct)
                .ConfigureAwait(false);
            {
                // Same lock key and text rendering as AcceptDriverTripService.
                // Sorted acquisition keeps concurrent multi-id queries
                // deadlock-free; a single Accept only ever holds one of them.
                foreach (var id in ids.OrderBy(x => x))
                {
                    await db.Database.ExecuteSqlInterpolatedAsync(
                        $"SELECT pg_advisory_xact_lock(hashtextextended({id.ToString()}, 0))", ct)
                        .ConfigureAwait(false);
                }

                var rows = await db.RuntimeOperations.AsNoTracking()
                    .Where(x => x.Kind == "Accept" && ids.Contains(x.OperationId))
                    .Select(x => new DriverOperationRow(
                        x.OperationId, x.DriverId, x.ReservationId, x.CommandJson, x.Version))
                    .ToListAsync(ct)
                    .ConfigureAwait(false);

                await tx.CommitAsync(ct).ConfigureAwait(false);

                var byId = rows.ToDictionary(x => x.OperationId);
                var results = new List<DriverOperationQueryItem>(ids.Length);
                foreach (var id in ids)
                {
                    byId.TryGetValue(id, out var row);
                    var item = MapResult(id, request.DriverId, row);
                    if (item is null)
                        return new QueryDriverOperationsOutcome.DependencyUnavailable(
                            "malformed-committed-operation");
                    results.Add(item);
                }

                return new QueryDriverOperationsOutcome.Queried(results);
            }
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception ex) when (DriverDbErrors.IsCallerCanceledQuery(ex, ct))
        {
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (Exception ex) when (DriverDbErrors.IsConnectionFailure(ex, ct))
        {
            return new QueryDriverOperationsOutcome.DependencyUnavailable(
                "degraded:driver-db-unavailable");
        }
    }

    /// <summary>
    /// Pure row-to-result mapping. Exactly one of the three contract outcomes
    /// is produced for a usable row. <c>null</c> means the row exists for this
    /// Driver but its stored command is unreadable/inconsistent: the caller
    /// must report an unknown outcome, never a fabricated NotFound.
    /// </summary>
    internal static DriverOperationQueryItem? MapResult(
        Guid operationId,
        string authenticatedDriverId,
        DriverOperationRow? row)
    {
        if (row is null)
            return new DriverOperationQueryItem(operationId, "NotFound");
        if (!string.Equals(row.DriverId, authenticatedDriverId, StringComparison.Ordinal))
            return new DriverOperationQueryItem(operationId, "NotOwned");

        DriverRuntimeCommand? command;
        try
        {
            command = JsonSerializer.Deserialize<DriverRuntimeCommand>(row.CommandJson);
        }
        catch (JsonException)
        {
            return null;
        }

        if (command is null ||
            command.OperationId != operationId ||
            !string.Equals(command.DriverId, authenticatedDriverId, StringComparison.Ordinal) ||
            command.ReservationId != row.ReservationId)
            return null;

        return new DriverOperationQueryItem(operationId, "Committed",
            command.TripId, command.ReservationId, command.MatchingRound,
            command.ExpectedVersion, command.CorrelationId, row.Version);
    }
}

public sealed record DriverOperationsQueryRequest(IReadOnlyList<Guid> OperationIds, string DriverId);

public sealed record DriverOperationQueryItem(
    Guid OperationId,
    string Outcome,
    Guid? TripId = null,
    Guid? ReservationId = null,
    int? MatchingRound = null,
    int? ExpectedVersion = null,
    string? CorrelationId = null,
    int? Version = null);

public abstract record QueryDriverOperationsOutcome
{
    public sealed record Queried(IReadOnlyList<DriverOperationQueryItem> Results) : QueryDriverOperationsOutcome;

    public sealed record ValidationFailure(string Reason) : QueryDriverOperationsOutcome;

    public sealed record DependencyUnavailable(string Reason) : QueryDriverOperationsOutcome;
}
