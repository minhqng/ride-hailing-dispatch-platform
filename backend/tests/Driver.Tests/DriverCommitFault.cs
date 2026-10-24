using System.Data.Common;
using Microsoft.EntityFrameworkCore.Diagnostics;
using System.Collections.Concurrent;

namespace Driver.Tests;

internal enum DriverFaultPoint
{
    BeforeReserveCommit,
    AfterReserveCommitBeforeResponse,
    BeforeReleaseCommit,
    AfterReleaseCommitBeforeResponse,
}

internal sealed record DriverFaultIdentity(string DriverId, Guid TripId, Guid ReservationId);

// A private options instance binds this interceptor to one exact service call.
// No production assembly, configuration, environment variable or DI registration
// can activate it. EF supplies the actual provider transaction boundaries.
internal sealed class DriverCommitFault(DriverFaultPoint point, DriverFaultIdentity identity) : DbTransactionInterceptor, IDisposable
{
    private readonly TaskCompletionSource _entered = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly TaskCompletionSource _resume = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly ConcurrentDictionary<Guid, byte> _matched = new();
    public string Name => "Driver." + point;
    public DriverFaultIdentity Identity { get; } = identity;
    public Exception? Failure { get; init; }
    public TimeSpan Deadline { get; init; } = TimeSpan.FromSeconds(15);
    public Task Entered => _entered.Task.WaitAsync(TimeSpan.FromSeconds(15));
    public void Resume() => _resume.TrySetResult();
    public void Dispose()
    {
        Resume();
        _matched.Clear();
    }

    private async Task ReachAsync(CancellationToken ct)
    {
        _entered.TrySetResult();
        await _resume.Task.WaitAsync(Deadline, ct);
        if (Failure is not null) throw Failure;
    }

    public override async ValueTask<InterceptionResult> TransactionCommittingAsync(
        DbTransaction transaction, TransactionEventData eventData, InterceptionResult result,
        CancellationToken cancellationToken = default)
    {
        var release = point is DriverFaultPoint.BeforeReleaseCommit or DriverFaultPoint.AfterReleaseCommitBeforeResponse;
        await using var command = transaction.Connection!.CreateCommand();
        command.Transaction = transaction;
        command.CommandText = "SELECT EXISTS (SELECT 1 FROM driver_reservation_history h JOIN drivers d ON d.driver_id = h.driver_id " +
            "WHERE h.driver_id = @driver AND h.trip_id = @trip AND h.reservation_id = @reservation AND " +
            (release ? "h.released_at IS NOT NULL AND d.status = 'AVAILABLE'"
                : "h.released_at IS NULL AND d.reservation_id = h.reservation_id AND d.reserved_trip_id = h.trip_id AND d.status = 'RESERVED'") + ")";
        foreach (var (name, value) in new (string, object)[] { ("driver", Identity.DriverId), ("trip", Identity.TripId), ("reservation", Identity.ReservationId) })
        {
            var parameter = command.CreateParameter();
            parameter.ParameterName = name;
            parameter.Value = value;
            command.Parameters.Add(parameter);
        }
        if (!(bool)(await command.ExecuteScalarAsync(cancellationToken))!) return result;
        if (point is DriverFaultPoint.BeforeReserveCommit or DriverFaultPoint.BeforeReleaseCommit)
            await ReachAsync(cancellationToken);
        else _matched.TryAdd(eventData.TransactionId, 0);
        return result;
    }

    public override async Task TransactionCommittedAsync(DbTransaction transaction,
        TransactionEndEventData eventData, CancellationToken cancellationToken = default)
    {
        if (_matched.TryRemove(eventData.TransactionId, out _))
            await ReachAsync(cancellationToken);
    }
}
