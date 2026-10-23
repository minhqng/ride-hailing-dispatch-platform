using System.Data;
using Driver.Domain;
using Driver.Infrastructure.Persistence;
using Driver.Messaging;
using Microsoft.EntityFrameworkCore;

namespace Driver.Application;

/// <summary>Shared transaction protocol for the two exact assignment transitions.</summary>
internal sealed class DriverTripLifecycleService(DbContextOptions<DriverDbContext> options,
    TimeProvider clock, IDriverReservationProjection projection, ITripLifecycleAuthority authority)
{
    internal async Task<DriverTripLifecycleOutcome> ExecuteAsync(DriverTripOperation operation,
        DriverTripLifecycleRequest request, CancellationToken ct)
    {
        ArgumentNullException.ThrowIfNull(request);
        if (string.IsNullOrWhiteSpace(request.DriverId) || request.TripId == Guid.Empty ||
            request.ReservationId == Guid.Empty || request.OperationId == Guid.Empty ||
            string.IsNullOrWhiteSpace(request.TrustedSource) || request.TrustedSource.Length > 128 ||
            request.MatchingRound < 0 || request.ExpectedVersion < 0 || request.ExpectedVersion == int.MaxValue ||
            (request.Lineage?.MatchingRound is { } round && round != request.MatchingRound))
            return new DriverTripLifecycleOutcome.ValidationFailure("invalid-lifecycle-command");
        ct.ThrowIfCancellationRequested();
        try
        {
            // Receipts report past Driver commits even if Trip permission was subsequently revoked.
            var replay = await ObserveReceiptAsync(operation, request, ct);
            if (replay is not null) return replay;

            TripLifecycleEvidence evidence;
            using (var authorityTimeout = CancellationTokenSource.CreateLinkedTokenSource(ct))
            {
                authorityTimeout.CancelAfter(TimeSpan.FromSeconds(5));
                try
                {
                    evidence = await authority.CheckAsync(operation, request, authorityTimeout.Token)
                        .WaitAsync(authorityTimeout.Token);
                }
                catch (OperationCanceledException) when (!ct.IsCancellationRequested)
                { return new DriverTripLifecycleOutcome.AuthorityUnavailable(); }
                catch (TripLifecycleAuthorityUnavailableException)
                { return new DriverTripLifecycleOutcome.AuthorityUnavailable(); }
            }
            if (evidence.Permission == TripLifecyclePermission.Denied)
                return new DriverTripLifecycleOutcome.AuthorityDenied();
            if (evidence.Permission != TripLifecyclePermission.Granted ||
                evidence.Operation != operation || evidence.Command != request)
                return new DriverTripLifecycleOutcome.AuthorityUnknown();

            await using var db = new DriverDbContext(options);
            await using var tx = await db.Database.BeginTransactionAsync(IsolationLevel.ReadCommitted, ct);
            // Global operation arbitration precedes Driver row locks. It prevents key reuse across Drivers.
            await LockOperationAsync(db, operation, request, ct);
            var row = await ReserveDriverService.LockRowAsync(db, request.DriverId, ct);
            var receipt = await FindReceiptAsync(db, operation, request, ct);
            if (receipt is not null)
            {
                await tx.RollbackAsync(CancellationToken.None);
                return await ReceiptOutcomeAsync(operation, request, receipt, row, ct);
            }
            if (row is null) return new DriverTripLifecycleOutcome.Conflict("driver-not-found");
            if (row.ReservationId != request.ReservationId || row.ReservedTripId != request.TripId)
                return new DriverTripLifecycleOutcome.Conflict("assignment-mismatch");
            if (row.Status != (operation == DriverTripOperation.Start ? DriverStatus.Reserved : DriverStatus.OnTrip))
                return new DriverTripLifecycleOutcome.Conflict("state-mismatch");
            if (row.Version != request.ExpectedVersion)
                return new DriverTripLifecycleOutcome.Conflict("version-mismatch");
            var history = await db.ReservationHistory.AsNoTracking()
                .SingleOrDefaultAsync(x => x.ReservationId == request.ReservationId, ct);
            if (history is null || history.DriverId != request.DriverId || history.TripId != request.TripId ||
                history.ReleasedAt is not null || history.CompletedAt is not null)
                return new DriverTripLifecycleOutcome.Conflict("history-mismatch");
            if (history.MatchingRound is null || history.MatchingRound != request.MatchingRound)
                return new DriverTripLifecycleOutcome.Conflict("round-mismatch");
            if (operation == DriverTripOperation.Start ? history.StartedAt is not null : history.StartedAt is null)
                return new DriverTripLifecycleOutcome.Conflict("operation-mismatch");

            var aggregate = new DriverAggregate(row.DriverId, row.Status, row.Version,
                row.ReservationId, row.ReservedTripId);
            var transitioned = operation == DriverTripOperation.Start
                ? aggregate.TryMarkOnTripExact(request.ReservationId, request.TripId)
                : aggregate.TryCompleteTripExact(request.ReservationId, request.TripId);
            if (!transitioned) throw new InvalidOperationException("Validated lifecycle guard rejected exact assignment.");
            var now = clock.GetUtcNow().UtcDateTime;
            var affected = operation == DriverTripOperation.Start
                ? await db.Database.ExecuteSqlInterpolatedAsync($"""
                    UPDATE drivers SET status = 'ON_TRIP', version = {aggregate.Version}, updated_at = {now}
                    WHERE driver_id = {request.DriverId} AND status = 'RESERVED' AND version = {row.Version}
                    AND reservation_id = {request.ReservationId} AND reserved_trip_id = {request.TripId}
                    """, ct)
                : await db.Database.ExecuteSqlInterpolatedAsync($"""
                    UPDATE drivers SET status = 'AVAILABLE', reservation_id = NULL, reserved_trip_id = NULL,
                    version = {aggregate.Version}, updated_at = {now}
                    WHERE driver_id = {request.DriverId} AND status = 'ON_TRIP' AND version = {row.Version}
                    AND reservation_id = {request.ReservationId} AND reserved_trip_id = {request.TripId}
                    """, ct);
            if (affected != 1) throw new InvalidOperationException("Lifecycle Driver write did not affect exactly one row.");
            affected = operation == DriverTripOperation.Start
                ? await db.Database.ExecuteSqlInterpolatedAsync($"""
                    UPDATE driver_reservation_history SET started_at = {now}, version_at_start = {aggregate.Version},
                    start_expected_version = {request.ExpectedVersion}, start_source = {request.TrustedSource},
                    start_operation_id = {request.OperationId}, start_correlation_id = {(request.Lineage == null ? null : request.Lineage.CorrelationId)},
                    start_causation_id = {(request.Lineage == null ? null : request.Lineage.CausationId)}, start_lineage_present = {request.Lineage != null}, start_lineage_round = {(request.Lineage == null ? null : request.Lineage.MatchingRound)}
                    WHERE reservation_id = {request.ReservationId} AND started_at IS NULL AND completed_at IS NULL AND released_at IS NULL
                    """, ct)
                : await db.Database.ExecuteSqlInterpolatedAsync($"""
                    UPDATE driver_reservation_history SET completed_at = {now}, version_at_completion = {aggregate.Version},
                    completion_expected_version = {request.ExpectedVersion}, completion_source = {request.TrustedSource},
                    completion_operation_id = {request.OperationId}, completion_correlation_id = {(request.Lineage == null ? null : request.Lineage.CorrelationId)},
                    completion_causation_id = {(request.Lineage == null ? null : request.Lineage.CausationId)}, completion_lineage_present = {request.Lineage != null}, completion_lineage_round = {(request.Lineage == null ? null : request.Lineage.MatchingRound)}
                    WHERE reservation_id = {request.ReservationId} AND started_at IS NOT NULL AND completed_at IS NULL AND released_at IS NULL
                    """, ct);
            if (affected != 1) throw new InvalidOperationException("Lifecycle history write did not affect exactly one row.");
            var lineage = new DriverEventLineage(history.MatchingRound, request.Lineage?.CorrelationId,
                request.Lineage?.CausationId);
            await DriverOutboxWriter.WriteAsync(db, request.DriverId, aggregate.Version,
                operation == DriverTripOperation.Start ? DriverTransitionEvents.TripStarted : DriverTransitionEvents.TripCompleted,
                now, lineage, request.TripId, request.ReservationId, ct: ct);
            await tx.CommitAsync(ct);
            return new DriverTripLifecycleOutcome.Applied(aggregate.Version,
                await RefreshAsync(row.DriverId, aggregate.Status, aggregate.Version, ct));
        }
        catch (Exception ex) when (DriverDbErrors.IsCallerCanceledQuery(ex, ct))
        { ct.ThrowIfCancellationRequested(); throw; }
        catch (Exception ex) when (DriverDbErrors.IsConnectionFailure(ex, ct))
        { return new DriverTripLifecycleOutcome.DependencyUnavailable(); }
    }

    private async Task<DriverTripLifecycleOutcome?> ObserveReceiptAsync(DriverTripOperation operation,
        DriverTripLifecycleRequest request, CancellationToken ct)
    {
        await using var db = new DriverDbContext(options);
        await using var tx = await db.Database.BeginTransactionAsync(IsolationLevel.ReadCommitted, ct);
        await LockOperationAsync(db, operation, request, ct);
        var row = await ReserveDriverService.LockRowAsync(db, request.DriverId, ct);
        var history = await FindReceiptAsync(db, operation, request, ct);
        await tx.RollbackAsync(CancellationToken.None);
        return history is null ? null : await ReceiptOutcomeAsync(operation, request, history, row, ct);
    }

    private static Task LockOperationAsync(DriverDbContext db, DriverTripOperation operation,
        DriverTripLifecycleRequest request, CancellationToken ct)
    {
        // A stable length-prefixed identity avoids ambiguous concatenations and process hash randomization.
        var bytes = System.Text.Encoding.UTF8.GetBytes($"{operation}:{request.TrustedSource.Length}:{request.TrustedSource}:{request.OperationId:D}");
        var key = System.Buffers.Binary.BinaryPrimitives.ReadInt64BigEndian(System.Security.Cryptography.SHA256.HashData(bytes));
        return db.Database.ExecuteSqlInterpolatedAsync($"SELECT pg_advisory_xact_lock({key})", ct);
    }

    private static Task<DriverReservationHistoryRecord?> FindReceiptAsync(DriverDbContext db,
        DriverTripOperation operation, DriverTripLifecycleRequest request, CancellationToken ct) =>
        operation == DriverTripOperation.Start
            ? db.ReservationHistory.AsNoTracking().SingleOrDefaultAsync(x => x.StartSource == request.TrustedSource && x.StartOperationId == request.OperationId, ct)
            : db.ReservationHistory.AsNoTracking().SingleOrDefaultAsync(x => x.CompletionSource == request.TrustedSource && x.CompletionOperationId == request.OperationId, ct);

    private async Task<DriverTripLifecycleOutcome> ReceiptOutcomeAsync(DriverTripOperation operation,
        DriverTripLifecycleRequest request, DriverReservationHistoryRecord h,
        ReserveDriverService.LockedDriverRow? row, CancellationToken ct)
    {
        var start = operation == DriverTripOperation.Start;
        if (h.DriverId != request.DriverId || h.TripId != request.TripId || h.ReservationId != request.ReservationId ||
            h.MatchingRound != request.MatchingRound || (start ? h.StartExpectedVersion : h.CompletionExpectedVersion) != request.ExpectedVersion ||
            (start ? h.StartLineagePresent : h.CompletionLineagePresent) != (request.Lineage is not null) ||
            (start ? h.StartLineageRound : h.CompletionLineageRound) != request.Lineage?.MatchingRound ||
            (start ? h.StartCorrelationId : h.CompletionCorrelationId) != request.Lineage?.CorrelationId ||
            (start ? h.StartCausationId : h.CompletionCausationId) != request.Lineage?.CausationId)
            return new DriverTripLifecycleOutcome.Conflict("operation-identity-reused");
        if (row is null) throw new InvalidOperationException("Lifecycle receipt has no current Driver row.");
        return new DriverTripLifecycleOutcome.Replay((start ? h.VersionAtStart : h.VersionAtCompletion)!.Value,
            await RefreshAsync(row.DriverId, row.Status, row.Version, ct));
    }

    private async Task<ReservationProjectionOutcome> RefreshAsync(string driverId, DriverStatus status, int version, CancellationToken ct)
    {
        try { return await projection.RefreshAsync(driverId, status, version, ct); }
        catch (Exception) { return new(ReservationProjectionResult.Degraded, "degraded:projection-error"); }
    }
}
