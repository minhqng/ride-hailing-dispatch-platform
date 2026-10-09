using System.Data;
using Driver.Domain;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Storage;

namespace Driver.Application;

/// <summary>
/// W7 Driver-owned read-only reservation outcome query (task §§30–34;
/// docs/01 §6.4). Observes ONE consistent snapshot
/// (<c>REPEATABLE READ, READ ONLY</c>): the driver row by PK plus the
/// history row by PK. No row locks (<c>FOR UPDATE</c> would be a
/// write-intent lock) and no mutation on any path.
///
/// Observation precedence (exact-identity first, current-vs-historical
/// never confused):
/// <code>
/// exact (D,T,R) currently owned + history active   → CurrentlyOwned
/// exact (D,T,R) historically released              → HistoricallyReleased
/// current row owned by another binding             → CurrentlyOwnedByOther
/// current/history contradict, or R contradicts     → ContradictoryIdentity
///   history binding
/// neither current nor historical evidence          → NotObserved (non-terminal)
/// </code>
///
/// A history row establishes that R WAS durably committed for its original
/// D/T; a released_at value establishes it was subsequently released
/// through the guarded path. Neither proves current Trip FSM state.
/// </summary>
public sealed class QueryReservationOutcomeService
{
    private readonly DbContextOptions<DriverDbContext> _dbOptions;

    public QueryReservationOutcomeService(DbContextOptions<DriverDbContext> dbOptions)
    {
        _dbOptions = dbOptions ?? throw new ArgumentNullException(nameof(dbOptions));
    }

    public async Task<QueryReservationOutcome> QueryAsync(
        QueryReservationOutcomeRequest request,
        CancellationToken ct = default)
    {
        if (request is null) throw new ArgumentNullException(nameof(request));
        if (string.IsNullOrWhiteSpace(request.DriverId))
            return new QueryReservationOutcome.ValidationFailure("driverId must be non-blank.");
        if (request.TripId == Guid.Empty)
            return new QueryReservationOutcome.ValidationFailure("tripId must be non-empty.");
        if (request.ReservationId == Guid.Empty)
            return new QueryReservationOutcome.ValidationFailure("reservationId must be non-empty.");

        ct.ThrowIfCancellationRequested();

        try
        {
            await using var db = new DriverDbContext(_dbOptions);
            await using var tx = await db.Database
                .BeginTransactionAsync(IsolationLevel.RepeatableRead, ct)
                .ConfigureAwait(false);
            {
                var row = await ReadDriverRowAsync(db, request.DriverId, ct).ConfigureAwait(false);
                var history = await ReserveDriverService.LookupHistoryAsync(
                    db, request.ReservationId, ct).ConfigureAwait(false);
                await tx.CommitAsync(ct).ConfigureAwait(false);

                var currentOwnedByThis =
                    row is not null &&
                    (row.Status == DriverStatus.Reserved || row.Status == DriverStatus.OnTrip) &&
                    row.ReservationId == request.ReservationId &&
                    row.ReservedTripId == request.TripId;

                var historyExact =
                    history is not null &&
                    string.Equals(history.DriverId, request.DriverId, StringComparison.Ordinal) &&
                    history.TripId == request.TripId;

                // 1. Currently owned + corroborated by active history.
                if (currentOwnedByThis)
                {
                    if (historyExact && history!.ReleasedAt is null)
                        return new QueryReservationOutcome.CurrentlyOwned(
                            request.DriverId, request.TripId, request.ReservationId, row!.Version);
                    // Current R/T but history missing, released, or bound
                    // elsewhere → contradictory durable truth.
                    return new QueryReservationOutcome.ContradictoryIdentity(
                        history is null
                            ? "current-without-history"
                            : history.ReleasedAt is not null
                                ? "current-but-historically-released"
                                : "current-contradicts-history-binding");
                }

                // 2. Exact historical release. This is durable fact even when
                // a newer reservation has since become current (the old R was
                // committed, then released) — the reconciler's answer for
                // "was my old release durable?".
                if (historyExact && history!.ReleasedAt is not null)
                    return new QueryReservationOutcome.HistoricallyReleased(
                        request.DriverId, request.TripId, request.ReservationId,
                        history.ReleasedAt.Value);

                // 3. Same R names a different durable binding → the query
                // identity itself is wrong. Never success, and never masked
                // as a plain other-owner: the durable binding contradiction
                // is the sharper truth. (An exact historical release was
                // already answered above, so this is active-or-absent
                // history bound elsewhere.)
                if (history is not null && !historyExact)
                    return new QueryReservationOutcome.ContradictoryIdentity(
                        "reservation-bound-elsewhere");

                // 4. Currently owned by another binding (RESERVED or ON_TRIP
                // under any other R/T). R is not current.
                if (row is not null &&
                    (row.Status == DriverStatus.Reserved || row.Status == DriverStatus.OnTrip) &&
                    row.ReservationId is not null)
                {
                    // Active exact history but a different current owner is
                    // contradictory durable truth, not a plain other-owner.
                    if (historyExact)
                        return new QueryReservationOutcome.ContradictoryIdentity(
                            "history-active-but-owned-by-other");
                    return new QueryReservationOutcome.CurrentlyOwnedByOther(
                        request.DriverId, ToStatusToken(row.Status),
                        row.ReservationId, row.ReservedTripId);
                }

                // 5. Active exact history but no current owner → the row was
                // cleared without completing history: contradictory, never
                // fabricated ownership either way.
                if (historyExact)
                    return new QueryReservationOutcome.ContradictoryIdentity(
                        "history-active-without-current-owner");

                // 6. Nothing committed visible at this snapshot. Non-terminal:
                // an in-flight reserve could still commit later.
                return new QueryReservationOutcome.NotObserved(
                    request.DriverId, request.TripId, request.ReservationId);
            }
        }
        catch (Exception ex) when (DriverDbErrors.IsCallerCanceledQuery(ex, ct))
        {
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (Exception ex) when (DriverDbErrors.IsConnectionFailure(ex, ct))
        {
            return new QueryReservationOutcome.DependencyUnavailable(
                "degraded:driver-db-unavailable");
        }
    }

    private static async Task<ReserveDriverService.LockedDriverRow?> ReadDriverRowAsync(
        DriverDbContext db,
        string driverId,
        CancellationToken ct)
    {
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.Transaction = db.Database.CurrentTransaction?.GetDbTransaction();
        cmd.CommandText =
            "SELECT driver_id, status, version, reservation_id, reserved_trip_id " +
            "FROM drivers WHERE driver_id = $1";
        var idParam = cmd.CreateParameter();
        idParam.Value = driverId;
        cmd.Parameters.Add(idParam);

        await using var reader = await cmd.ExecuteReaderAsync(ct).ConfigureAwait(false);
        if (!await reader.ReadAsync(ct).ConfigureAwait(false))
            return null;

        var id = reader.GetString(0);
        var status = ParseStatus(reader.GetString(1));
        var version = reader.GetInt32(2);
        Guid? reservationId = await reader.IsDBNullAsync(3, ct).ConfigureAwait(false)
            ? null : reader.GetGuid(3);
        Guid? reservedTripId = await reader.IsDBNullAsync(4, ct).ConfigureAwait(false)
            ? null : reader.GetGuid(4);
        return new ReserveDriverService.LockedDriverRow(id, status, version, reservationId, reservedTripId);
    }

    private static DriverStatus ParseStatus(string status) => status switch
    {
        "OFFLINE" => DriverStatus.Offline,
        "AVAILABLE" => DriverStatus.Available,
        "RESERVED" => DriverStatus.Reserved,
        "ON_TRIP" => DriverStatus.OnTrip,
        _ => throw new InvalidOperationException(
            $"Persisted driver status '{status}' is unknown; refusing to decide."),
    };

    private static string ToStatusToken(DriverStatus status) => status switch
    {
        DriverStatus.Offline => "OFFLINE",
        DriverStatus.Available => "AVAILABLE",
        DriverStatus.Reserved => "RESERVED",
        DriverStatus.OnTrip => "ON_TRIP",
        _ => "UNKNOWN",
    };
}
