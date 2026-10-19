using Driver.Domain;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Driver.Application;

/// <summary>
/// Authoritative Driver read boundary for HTTP state and location ingress.
/// Redis remains a derived discovery projection and is never consulted here.
/// </summary>
public sealed class DriverStateReader
{
    private readonly DbContextOptions<DriverDbContext> _dbOptions;

    public DriverStateReader(DbContextOptions<DriverDbContext> dbOptions) =>
        _dbOptions = dbOptions ?? throw new ArgumentNullException(nameof(dbOptions));

    public async Task<DriverStateReadOutcome> ReadAsync(string driverId, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(driverId))
            return new DriverStateReadOutcome.ValidationFailure("driverId must be non-blank.");

        ct.ThrowIfCancellationRequested();
        try
        {
            await using var db = new DriverDbContext(_dbOptions);
            var row = await db.Drivers.AsNoTracking()
                .SingleOrDefaultAsync(x => x.DriverId == driverId, ct)
                .ConfigureAwait(false);
            if (row is null)
                return new DriverStateReadOutcome.NotFound();

            return ToFound(row);
        }
        catch (Exception ex) when (DriverDbErrors.IsCallerCanceledQuery(ex, ct))
        {
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (Exception ex) when (DriverDbErrors.IsConnectionFailure(ex, ct))
        {
            return new DriverStateReadOutcome.DependencyUnavailable("degraded:driver-db-unavailable");
        }
    }

    internal static DriverStateReadOutcome.Found ToFound(DriverRecord row) => new(
                row.DriverId,
                ParseStatus(row.Status),
                row.Version,
                row.ReservedTripId,
                row.ReservationId,
                row.UpdatedAt,
                row.LifecycleSessionId,
                row.LifecycleSequenceNo,
                row.LifecycleCapturedAt,
                row.SessionEpoch);

    private static DriverStatus ParseStatus(string status) => status switch
    {
        DriverRowStatuses.Offline => DriverStatus.Offline,
        DriverRowStatuses.Available => DriverStatus.Available,
        DriverRowStatuses.Reserved => DriverStatus.Reserved,
        DriverRowStatuses.OnTrip => DriverStatus.OnTrip,
        _ => throw new InvalidOperationException($"Persisted driver status '{status}' is unknown; refusing to read it as canonical state."),
    };
}

public abstract record DriverStateReadOutcome
{
    public sealed record Found(
        string DriverId,
        DriverStatus Status,
        int Version,
        Guid? CurrentTripId,
        Guid? CurrentReservationId,
        DateTime UpdatedAt,
        string? LifecycleSessionId,
        long? LifecycleSequenceNo,
        DateTime? LifecycleCapturedAt,
        long SessionEpoch = 0) : DriverStateReadOutcome;

    public sealed record NotFound : DriverStateReadOutcome;
    public sealed record ValidationFailure(string Reason) : DriverStateReadOutcome;
    public sealed record DependencyUnavailable(string Reason) : DriverStateReadOutcome;
}
