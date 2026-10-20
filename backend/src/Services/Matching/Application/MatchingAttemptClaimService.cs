using System.Data;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Storage;
using Npgsql;

namespace Matching.Application;

/// <summary>
/// W7 U1 Matching-local durable attempt-state foundation (B-W07-04/05/08
/// local prerequisites). Driver-independent: no Driver HTTP, no Trip DB, no
/// transport, no scheduler, no reconciler, no broker. Owns ONLY the
/// Matching-local claim and uncertainty primitives inside the Matching
/// database.
///
/// Algorithm (docs/01 §6.3 local half, §3.6):
/// <code>
/// BEGIN READ COMMITTED
/// SELECT matching_rounds row WHERE trip_id = T AND matching_round = M FOR UPDATE
/// verify round exists and status = 'PROCESSING'
/// load all attempts for (T, M) ORDER BY ordinal (dense 0..N-1, else loud)
/// verify target ordinal exists and is READY (else AlreadyClaimed/InvalidTransition)
/// verify no IN_FLIGHT attempt exists (else BlockedByActiveAttempt)
/// verify no UNKNOWN attempt exists (else BlockedByUncertainAttempt)
/// verify no RESERVED attempt exists (else BlockedByConfirmedWinner)
/// verify every earlier ordinal is REJECTED (else PredecessorNotConclusivelyRejected)
/// UPDATE matching_attempts SET status='IN_FLIGHT', updated_at=now
///   WHERE trip_id=T AND matching_round=M AND ordinal=N AND status='READY'
/// require affected == 1 (else loud)
/// COMMIT
/// </code>
///
/// Uncertainty (<c>MarkUnknownAsync</c>) uses the SAME round-row lock ordering:
/// <code>
/// BEGIN READ COMMITTED
/// SELECT round FOR UPDATE; verify PROCESSING
/// load target attempt; verify reservation identity
/// IN_FLIGHT + same R → UPDATE to UNKNOWN (exactly once)
/// UNKNOWN + same R → idempotent no-op (no write)
/// wrong R → ReservationMismatch (no mutation)
/// READY → InvalidTransition (never direct READY→UNKNOWN)
/// RESERVED/REJECTED → InvalidTransition (never downgraded)
/// COMMIT/ROLLBACK accordingly
/// </code>
///
/// No external network I/O while holding the transaction. No Redis, no
/// Driver I/O, no process-local semaphore as authority: the round-row lock
/// plus the fenced UPDATE predicate plus the partial-unique defense
/// (<c>UX_matching_attempts_round_claim</c>) are the only contention controls.
/// Each call uses its own DbContext/connection; the service holds no mutable
/// state and is safe to share across concurrent workers.
///
/// Identity freeze: claim and uncertainty never mint a reservationId, never
/// change driverId/version/ordinal, never mutate the snapshot. W5 minting
/// occurs only when first creating the entire ledger.
///
/// Terminal states (RESERVED/REJECTED) are schema-recognized but NEVER
/// written by this U1 production service: there is no authenticated Driver
/// outcome source in U1. Tests seed them via explicitly labeled fixtures to
/// prove gating; future integrated slices will own conclusive finalization
/// with verified evidence.
/// </summary>
public sealed class MatchingAttemptClaimService
{
    private readonly DbContextOptions<MatchingDbContext> _dbOptions;
    private readonly TimeProvider _clock;

    public MatchingAttemptClaimService(
        DbContextOptions<MatchingDbContext> dbOptions,
        TimeProvider clock)
    {
        _dbOptions = dbOptions ?? throw new ArgumentNullException(nameof(dbOptions));
        _clock = clock ?? throw new ArgumentNullException(nameof(clock));
    }

    // Exact production SQL (evidence §F). Parameterized, no composition.
    // Internal for test inspection (production execution path uses these
    // exact strings via parameterized NpgsqlCommand in the claim transaction).
    internal const string RoundLockSql =
        "SELECT status FROM matching_rounds WHERE trip_id = $1 AND matching_round = $2 FOR UPDATE";

    internal const string LoadAttemptsSql =
        "SELECT ordinal, driver_id, reservation_id, observed_driver_version, status, created_at, updated_at " +
        "FROM matching_attempts WHERE trip_id = $1 AND matching_round = $2 ORDER BY ordinal";

    internal const string ClaimUpdateSql =
        "UPDATE matching_attempts SET status = $1, updated_at = $2 " +
        "WHERE trip_id = $3 AND matching_round = $4 AND ordinal = $5 AND status = 'READY'";

    internal const string UnknownUpdateSql =
        "UPDATE matching_attempts SET status = 'UNKNOWN', updated_at = $1 " +
        "WHERE trip_id = $2 AND matching_round = $3 AND ordinal = $4 AND reservation_id = $5 AND status = 'IN_FLIGHT'";

    internal const string InspectAttemptSql =
        "SELECT ordinal, driver_id, reservation_id, observed_driver_version, status " +
        "FROM matching_attempts WHERE trip_id = $1 AND matching_round = $2 AND ordinal = $3";

    internal const string RoundExistsSql =
        "SELECT status FROM matching_rounds WHERE trip_id = $1 AND matching_round = $2";

    internal static Task<int> TouchProgressiveAsync(MatchingDbContext db, Guid tripId, int round, DateTime now, CancellationToken ct) =>
        db.Database.ExecuteSqlInterpolatedAsync($"UPDATE matching_rounds SET workflow_revision = workflow_revision + 1, updated_at = {now} WHERE trip_id = {tripId} AND matching_round = {round} AND progressive", ct);

    internal sealed record AttemptRow(
        int Ordinal,
        string DriverId,
        Guid ReservationId,
        int ObservedDriverVersion,
        string Status);

    /// <summary>
    /// Attempts the durable <c>READY → IN_FLIGHT</c> claim for one explicit
    /// ordinal. Ordered progression and dual gating are enforced inside one
    /// round-locked transaction. No network I/O inside.
    /// </summary>
    public async Task<MatchingAttemptClaimOutcome> TryClaimAsync(
        Guid tripId,
        int matchingRound,
        int ordinal,
        CancellationToken ct = default)
    {
        if (tripId == Guid.Empty)
            return new MatchingAttemptClaimOutcome.ValidationFailure("tripId must be non-empty.");
        if (matchingRound < 0)
            return new MatchingAttemptClaimOutcome.ValidationFailure("matchingRound must be non-negative.");
        if (ordinal < 0)
            return new MatchingAttemptClaimOutcome.ValidationFailure("ordinal must be non-negative.");

        ct.ThrowIfCancellationRequested();

        try
        {
            await using var db = new MatchingDbContext(_dbOptions);
            await using var tx = await db.Database
                .BeginTransactionAsync(IsolationLevel.ReadCommitted, ct)
                .ConfigureAwait(false);

            var roundStatus = await LockRoundAsync(db, tripId, matchingRound, ct).ConfigureAwait(false);
            if (roundStatus is null)
            {
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                return new MatchingAttemptClaimOutcome.RoundNotFound(tripId, matchingRound);
            }

            if (!string.Equals(roundStatus, MatchingRoundStatuses.Processing, StringComparison.Ordinal))
            {
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                return new MatchingAttemptClaimOutcome.InvalidTransition(
                    tripId, matchingRound, ordinal, $"round-{roundStatus}");
            }

            var attempts = await LoadAttemptsAsync(db, tripId, matchingRound, ct).ConfigureAwait(false);
            ValidateDense(attempts, tripId, matchingRound);

            var workflow = await db.MatchingRounds.AsNoTracking().SingleAsync(r => r.TripId == tripId && r.MatchingRound == matchingRound, ct);
            if (workflow.Progressive)
            {
                if (workflow.CancelRequested)
                    return new MatchingAttemptClaimOutcome.InvalidTransition(tripId, matchingRound, ordinal, "cancel-requested");
                var ledger = await db.MatchingAttempts.AsNoTracking().Where(a => a.TripId == tripId && a.MatchingRound == matchingRound)
                    .OrderBy(a => a.Ordinal).ToListAsync(ct);
                await ProgressiveLedgerValidator.ValidateAsync(db, workflow, ledger, ct);
            }

            var target = attempts.FirstOrDefault(a => a.Ordinal == ordinal);
            if (target is null)
            {
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                return new MatchingAttemptClaimOutcome.AttemptNotFound(tripId, matchingRound, ordinal);
            }

            // Target must be READY. A non-READY target is never claimed here:
            // IN_FLIGHT/UNKNOWN/RESERVED is a duplicate follower outcome,
            // REJECTED (or anything else) is an invalid transition.
            if (!string.Equals(target.Status, MatchingAttemptStatuses.Ready, StringComparison.Ordinal))
            {
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                if (string.Equals(target.Status, MatchingAttemptStatuses.InFlight, StringComparison.Ordinal) ||
                    string.Equals(target.Status, MatchingAttemptStatuses.Unknown, StringComparison.Ordinal) ||
                    string.Equals(target.Status, MatchingAttemptStatuses.Reserved, StringComparison.Ordinal))
                    return new MatchingAttemptClaimOutcome.AlreadyClaimed(
                        tripId, matchingRound, ordinal, target.Status);
                return new MatchingAttemptClaimOutcome.InvalidTransition(
                    tripId, matchingRound, ordinal, target.Status);
            }

            // Dual gate (docs/01 RHI-008): any unresolved or winning owner
            // blocks every other READY attempt in this round. Checked before
            // predecessor ordering so UNKNOWN/IN_FLIGHT/RESERVED produce
            // their specific block outcome even when they are also an
            // earlier ordinal.
            var inFlight = attempts.FirstOrDefault(a =>
                string.Equals(a.Status, MatchingAttemptStatuses.InFlight, StringComparison.Ordinal));
            if (inFlight is not null)
            {
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                return new MatchingAttemptClaimOutcome.BlockedByActiveAttempt(
                    tripId, matchingRound, ordinal, inFlight.Ordinal);
            }

            var unknown = attempts.FirstOrDefault(a =>
                string.Equals(a.Status, MatchingAttemptStatuses.Unknown, StringComparison.Ordinal));
            if (unknown is not null)
            {
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                return new MatchingAttemptClaimOutcome.BlockedByUncertainAttempt(
                    tripId, matchingRound, ordinal, unknown.Ordinal);
            }

            var reserved = attempts.FirstOrDefault(a =>
                string.Equals(a.Status, MatchingAttemptStatuses.Reserved, StringComparison.Ordinal));
            if (reserved is not null)
            {
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                return new MatchingAttemptClaimOutcome.BlockedByConfirmedWinner(
                    tripId, matchingRound, ordinal, reserved.Ordinal);
            }

            // Ordered ordinal progression: every earlier ordinal must be
            // conclusively REJECTED. Earlier READY (or any non-REJECTED that
            // survived the dual gate, which can only be READY or REJECTED)
            // blocks skipping.
            foreach (var earlier in attempts.Where(a => a.Ordinal < ordinal).OrderBy(a => a.Ordinal))
            {
                if (!string.Equals(earlier.Status, MatchingAttemptStatuses.Rejected, StringComparison.Ordinal))
                {
                    await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                    return new MatchingAttemptClaimOutcome.PredecessorNotConclusivelyRejected(
                        tripId, matchingRound, ordinal, earlier.Ordinal, earlier.Status);
                }
            }

            // Fenced write: only READY→IN_FLIGHT, identities untouched.
            var now = _clock.GetUtcNow().UtcDateTime;
            var affected = await ExecuteClaimUpdateAsync(db, now, tripId, matchingRound, ordinal, ct)
                .ConfigureAwait(false);
            if (affected != 1)
                throw new InvalidOperationException(
                    $"Matching claim write affected {affected} rows for ({tripId}, {matchingRound}, {ordinal}); refusing to commit a partial mutation.");

            await TouchProgressiveAsync(db, tripId, matchingRound, now, ct);

            await tx.CommitAsync(ct).ConfigureAwait(false);

            return new MatchingAttemptClaimOutcome.Claimed(new ClaimedAttempt(
                tripId, matchingRound, ordinal, target.DriverId, target.ReservationId, target.ObservedDriverVersion));
        }
        catch (Exception ex) when (IsCallerCanceledQuery(ex, ct))
        {
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (Exception ex) when (IsRoundClaimConflict(ex))
        {
            // Partial-unique defense fired: another writer committed an
            // IN_FLIGHT/UNKNOWN/RESERVED owner first (this transaction rolled
            // back). Classify the loser ONLY from canonical committed data.
            return await ClassifyClaimCollisionAsync(tripId, matchingRound, ordinal, ct).ConfigureAwait(false);
        }
        catch (Exception ex) when (IsConnectionFailure(ex, ct))
        {
            return new MatchingAttemptClaimOutcome.DependencyUnavailable("degraded:matching-db-unavailable");
        }
    }

    /// <summary>
    /// Records durable uncertainty (<c>IN_FLIGHT → UNKNOWN</c>) for the exact
    /// reservation owner. Idempotent replay of the same reservation is a
    /// no-op; wrong reservation, READY, or terminal states never transition.
    /// </summary>
    public async Task<MatchingAttemptUnknownOutcome> MarkUnknownAsync(
        Guid tripId,
        int matchingRound,
        int ordinal,
        Guid reservationId,
        CancellationToken ct = default)
    {
        if (tripId == Guid.Empty)
            return new MatchingAttemptUnknownOutcome.ValidationFailure("tripId must be non-empty.");
        if (matchingRound < 0)
            return new MatchingAttemptUnknownOutcome.ValidationFailure("matchingRound must be non-negative.");
        if (ordinal < 0)
            return new MatchingAttemptUnknownOutcome.ValidationFailure("ordinal must be non-negative.");
        if (reservationId == Guid.Empty)
            return new MatchingAttemptUnknownOutcome.ValidationFailure("reservationId must be non-empty.");

        ct.ThrowIfCancellationRequested();

        try
        {
            await using var db = new MatchingDbContext(_dbOptions);
            await using var tx = await db.Database
                .BeginTransactionAsync(IsolationLevel.ReadCommitted, ct)
                .ConfigureAwait(false);

            var roundStatus = await LockRoundAsync(db, tripId, matchingRound, ct).ConfigureAwait(false);
            if (roundStatus is null)
            {
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                return new MatchingAttemptUnknownOutcome.RoundNotFound(tripId, matchingRound);
            }

            if (!string.Equals(roundStatus, MatchingRoundStatuses.Processing, StringComparison.Ordinal))
            {
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                return new MatchingAttemptUnknownOutcome.InvalidTransition(
                    tripId, matchingRound, ordinal, $"round-{roundStatus}");
            }

            var attempts = await LoadAttemptsAsync(db, tripId, matchingRound, ct).ConfigureAwait(false);
            ValidateDense(attempts, tripId, matchingRound);

            var target = attempts.FirstOrDefault(a => a.Ordinal == ordinal);
            if (target is null)
            {
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                return new MatchingAttemptUnknownOutcome.AttemptNotFound(tripId, matchingRound, ordinal);
            }

            if (target.ReservationId != reservationId)
            {
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                return new MatchingAttemptUnknownOutcome.ReservationMismatch(tripId, matchingRound, ordinal);
            }

            if (string.Equals(target.Status, MatchingAttemptStatuses.Unknown, StringComparison.Ordinal))
            {
                // Idempotent replay: already UNKNOWN for the same R. No write.
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                return new MatchingAttemptUnknownOutcome.AlreadyUnknown(tripId, matchingRound, ordinal);
            }

            if (!string.Equals(target.Status, MatchingAttemptStatuses.InFlight, StringComparison.Ordinal))
            {
                // READY must not become UNKNOWN directly; RESERVED/REJECTED
                // are never downgraded to UNKNOWN.
                await tx.RollbackAsync(CancellationToken.None).ConfigureAwait(false);
                return new MatchingAttemptUnknownOutcome.InvalidTransition(
                    tripId, matchingRound, ordinal, target.Status);
            }

            var now = _clock.GetUtcNow().UtcDateTime;
            var affected = await ExecuteUnknownUpdateAsync(db, now, tripId, matchingRound, ordinal, reservationId, ct)
                .ConfigureAwait(false);
            if (affected != 1)
                throw new InvalidOperationException(
                    $"Matching UNKNOWN write affected {affected} rows for ({tripId}, {matchingRound}, {ordinal}); refusing to commit a partial mutation.");

            await TouchProgressiveAsync(db, tripId, matchingRound, now, ct);

            await tx.CommitAsync(ct).ConfigureAwait(false);

            return new MatchingAttemptUnknownOutcome.MarkedUnknown(new ClaimedAttempt(
                tripId, matchingRound, ordinal, target.DriverId, target.ReservationId, target.ObservedDriverVersion));
        }
        catch (Exception ex) when (IsCallerCanceledQuery(ex, ct))
        {
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (Exception ex) when (IsConnectionFailure(ex, ct))
        {
            return new MatchingAttemptUnknownOutcome.DependencyUnavailable("degraded:matching-db-unavailable");
        }
    }

    /// <summary>
    /// Bounded local recovery inspection: returns the persisted identity and
    /// durable state for one explicit attempt, plus a truthful reason. Never
    /// mutates, never sends HTTP, never mints identities, never advances the
    /// ordinal. Intended for future recovery orchestration after process
    /// restart (new service instance reads the same durable row).
    /// </summary>
    public async Task<MatchingAttemptInspectOutcome> InspectAttemptAsync(
        Guid tripId,
        int matchingRound,
        int ordinal,
        CancellationToken ct = default)
    {
        if (tripId == Guid.Empty)
            return new MatchingAttemptInspectOutcome.ValidationFailure("tripId must be non-empty.");
        if (matchingRound < 0)
            return new MatchingAttemptInspectOutcome.ValidationFailure("matchingRound must be non-negative.");
        if (ordinal < 0)
            return new MatchingAttemptInspectOutcome.ValidationFailure("ordinal must be non-negative.");

        ct.ThrowIfCancellationRequested();

        try
        {
            await using var db = new MatchingDbContext(_dbOptions);
            await db.Database.OpenConnectionAsync(ct).ConfigureAwait(false);
            try
            {
                var roundStatus = await ReadRoundStatusAsync(db, tripId, matchingRound, ct).ConfigureAwait(false);
                if (roundStatus is null)
                    return new MatchingAttemptInspectOutcome.RoundNotFound(tripId, matchingRound);

                var row = await ReadSingleAttemptAsync(db, tripId, matchingRound, ordinal, ct).ConfigureAwait(false);
                if (row is null)
                    return new MatchingAttemptInspectOutcome.AttemptNotFound(tripId, matchingRound, ordinal);

                return new MatchingAttemptInspectOutcome.Found(new MatchingAttemptRecoveryView(
                    tripId, matchingRound, ordinal, row.DriverId, row.ReservationId,
                    row.ObservedDriverVersion, row.Status, RecoveryReasonFor(row.Status)));
            }
            finally
            {
                await db.Database.CloseConnectionAsync().ConfigureAwait(false);
            }
        }
        catch (Exception ex) when (IsCallerCanceledQuery(ex, ct))
        {
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (Exception ex) when (IsConnectionFailure(ex, ct))
        {
            return new MatchingAttemptInspectOutcome.DependencyUnavailable("degraded:matching-db-unavailable");
        }
    }

    /// <summary>
    /// Bounded round-level inspection: all persisted attempts for one
    /// <c>(tripId, matchingRound)</c> in ordinal order. Single indexed query,
    /// no scan loop, no mutation. For restart-recovery evidence and
    /// W5-replay inspection.
    /// </summary>
    public async Task<IReadOnlyList<MatchingAttemptRecoveryView>> ListRoundAttemptsAsync(
        Guid tripId,
        int matchingRound,
        CancellationToken ct = default)
    {
        ct.ThrowIfCancellationRequested();
        await using var db = new MatchingDbContext(_dbOptions);
        await db.Database.OpenConnectionAsync(ct).ConfigureAwait(false);
        try
        {
            var attempts = await LoadAttemptsAsync(db, tripId, matchingRound, ct).ConfigureAwait(false);
            return attempts
                .OrderBy(a => a.Ordinal)
                .Select(a => new MatchingAttemptRecoveryView(
                    tripId, matchingRound, a.Ordinal, a.DriverId, a.ReservationId,
                    a.ObservedDriverVersion, a.Status, RecoveryReasonFor(a.Status)))
                .ToList();
        }
        finally
        {
            await db.Database.CloseConnectionAsync().ConfigureAwait(false);
        }
    }

    private static string RecoveryReasonFor(string status) => status switch
    {
        MatchingAttemptStatuses.InFlight =>
            "reconciliation-required:remote-outcome-unknown",
        MatchingAttemptStatuses.Unknown =>
            "reconciliation-required:remote-outcome-unknown",
        MatchingAttemptStatuses.Ready =>
            "no-reconciliation-required:not-claimed",
        MatchingAttemptStatuses.Reserved =>
            "no-reconciliation-required:conclusive-success",
        MatchingAttemptStatuses.Rejected =>
            "no-reconciliation-required:conclusive-rejection",
        _ => "no-reconciliation-required:unknown-state",
    };

    private static void ValidateDense(IReadOnlyList<AttemptRow> attempts, Guid tripId, int round)
    {
        var ordered = attempts.OrderBy(a => a.Ordinal).ToList();
        for (var i = 0; i < ordered.Count; i++)
        {
            if (ordered[i].Ordinal != i)
                throw new InvalidOperationException(
                    $"Matching attempt ledger for ({tripId}, {round}) is not dense 0..N-1; refusing to reorder contradictory state.");
        }
    }

    /// <summary>
    /// The production locking read. A dedicated parameterized command
    /// participates in the same EF transaction. Exact tested SQL; no dynamic
    /// composition.
    /// </summary>
    internal static async Task<string?> LockRoundAsync(
        MatchingDbContext db,
        Guid tripId,
        int matchingRound,
        CancellationToken ct)
    {
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.Transaction = db.Database.CurrentTransaction?.GetDbTransaction();
        cmd.CommandText = RoundLockSql;
        AddParam(cmd, tripId);
        AddParam(cmd, matchingRound);

        await using var reader = await cmd.ExecuteReaderAsync(ct).ConfigureAwait(false);
        if (!await reader.ReadAsync(ct).ConfigureAwait(false))
            return null;
        return reader.GetString(0);
    }

    internal static async Task<IReadOnlyList<AttemptRow>> LoadAttemptsAsync(
        MatchingDbContext db,
        Guid tripId,
        int matchingRound,
        CancellationToken ct)
    {
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.Transaction = db.Database.CurrentTransaction?.GetDbTransaction();
        cmd.CommandText = LoadAttemptsSql;
        AddParam(cmd, tripId);
        AddParam(cmd, matchingRound);

        var rows = new List<AttemptRow>();
        await using var reader = await cmd.ExecuteReaderAsync(ct).ConfigureAwait(false);
        while (await reader.ReadAsync(ct).ConfigureAwait(false))
        {
            rows.Add(new AttemptRow(
                reader.GetInt32(0),
                reader.GetString(1),
                reader.GetGuid(2),
                reader.GetInt32(3),
                reader.GetString(4)));
        }

        return rows;
    }

    private static async Task<int> ExecuteClaimUpdateAsync(
        MatchingDbContext db,
        DateTime nowUtc,
        Guid tripId,
        int matchingRound,
        int ordinal,
        CancellationToken ct)
    {
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.Transaction = db.Database.CurrentTransaction?.GetDbTransaction();
        cmd.CommandText = ClaimUpdateSql;
        AddParam(cmd, MatchingAttemptStatuses.InFlight);
        AddParam(cmd, nowUtc);
        AddParam(cmd, tripId);
        AddParam(cmd, matchingRound);
        AddParam(cmd, ordinal);
        return await cmd.ExecuteNonQueryAsync(ct).ConfigureAwait(false);
    }

    private static async Task<int> ExecuteUnknownUpdateAsync(
        MatchingDbContext db,
        DateTime nowUtc,
        Guid tripId,
        int matchingRound,
        int ordinal,
        Guid reservationId,
        CancellationToken ct)
    {
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.Transaction = db.Database.CurrentTransaction?.GetDbTransaction();
        cmd.CommandText = UnknownUpdateSql;
        AddParam(cmd, nowUtc);
        AddParam(cmd, tripId);
        AddParam(cmd, matchingRound);
        AddParam(cmd, ordinal);
        AddParam(cmd, reservationId);
        return await cmd.ExecuteNonQueryAsync(ct).ConfigureAwait(false);
    }

    private static async Task<string?> ReadRoundStatusAsync(
        MatchingDbContext db,
        Guid tripId,
        int matchingRound,
        CancellationToken ct)
    {
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.CommandText = RoundExistsSql;
        AddParam(cmd, tripId);
        AddParam(cmd, matchingRound);
        await using var reader = await cmd.ExecuteReaderAsync(ct).ConfigureAwait(false);
        if (!await reader.ReadAsync(ct).ConfigureAwait(false))
            return null;
        return reader.GetString(0);
    }

    private static async Task<AttemptRow?> ReadSingleAttemptAsync(
        MatchingDbContext db,
        Guid tripId,
        int matchingRound,
        int ordinal,
        CancellationToken ct)
    {
        var conn = db.Database.GetDbConnection();
        await using var cmd = conn.CreateCommand();
        cmd.CommandText = InspectAttemptSql;
        AddParam(cmd, tripId);
        AddParam(cmd, matchingRound);
        AddParam(cmd, ordinal);
        await using var reader = await cmd.ExecuteReaderAsync(ct).ConfigureAwait(false);
        if (!await reader.ReadAsync(ct).ConfigureAwait(false))
            return null;
        return new AttemptRow(
            reader.GetInt32(0),
            reader.GetString(1),
            reader.GetGuid(2),
            reader.GetInt32(3),
            reader.GetString(4));
    }

    private static void AddParam(System.Data.Common.DbCommand cmd, object value)
    {
        var p = cmd.CreateParameter();
        p.Value = value;
        cmd.Parameters.Add(p);
    }

    /// <summary>
    /// Post-collision classification from canonical committed data (fresh
    /// read, outside the rolled-back transaction). Only the expected partial
    /// unique index ever reaches here; anything else stays loud at the
    /// call site. Re-reads the round and attempts to return the truthful
    /// follower/blocked outcome for the requested ordinal.
    /// </summary>
    private async Task<MatchingAttemptClaimOutcome> ClassifyClaimCollisionAsync(
        Guid tripId,
        int matchingRound,
        int ordinal,
        CancellationToken ct)
    {
        await using var db = new MatchingDbContext(_dbOptions);
        await db.Database.OpenConnectionAsync(ct).ConfigureAwait(false);
        try
        {
            var roundStatus = await ReadRoundStatusAsync(db, tripId, matchingRound, ct).ConfigureAwait(false);
            if (roundStatus is null)
                throw new InvalidOperationException(
                    $"Matching round-claim unique violation for ({tripId}, {matchingRound}) " +
                    "but no committed round is visible; refusing to decide.");

            var attempts = await LoadAttemptsAsync(db, tripId, matchingRound, ct).ConfigureAwait(false);
            var target = attempts.FirstOrDefault(a => a.Ordinal == ordinal);
            if (target is not null &&
                !string.Equals(target.Status, MatchingAttemptStatuses.Ready, StringComparison.Ordinal) &&
                (string.Equals(target.Status, MatchingAttemptStatuses.InFlight, StringComparison.Ordinal) ||
                 string.Equals(target.Status, MatchingAttemptStatuses.Unknown, StringComparison.Ordinal) ||
                 string.Equals(target.Status, MatchingAttemptStatuses.Reserved, StringComparison.Ordinal)))
                return new MatchingAttemptClaimOutcome.AlreadyClaimed(
                    tripId, matchingRound, ordinal, target.Status);

            var inFlight = attempts.FirstOrDefault(a =>
                string.Equals(a.Status, MatchingAttemptStatuses.InFlight, StringComparison.Ordinal));
            if (inFlight is not null)
                return new MatchingAttemptClaimOutcome.BlockedByActiveAttempt(
                    tripId, matchingRound, ordinal, inFlight.Ordinal);

            var unknown = attempts.FirstOrDefault(a =>
                string.Equals(a.Status, MatchingAttemptStatuses.Unknown, StringComparison.Ordinal));
            if (unknown is not null)
                return new MatchingAttemptClaimOutcome.BlockedByUncertainAttempt(
                    tripId, matchingRound, ordinal, unknown.Ordinal);

            var reserved = attempts.FirstOrDefault(a =>
                string.Equals(a.Status, MatchingAttemptStatuses.Reserved, StringComparison.Ordinal));
            if (reserved is not null)
                return new MatchingAttemptClaimOutcome.BlockedByConfirmedWinner(
                    tripId, matchingRound, ordinal, reserved.Ordinal);

            throw new InvalidOperationException(
                $"Matching round-claim unique violation for ({tripId}, {matchingRound}) " +
                "but no committed IN_FLIGHT/UNKNOWN/RESERVED owner is visible; refusing to decide.");
        }
        finally
        {
            await db.Database.CloseConnectionAsync().ConfigureAwait(false);
        }
    }

    /// <summary>
    /// Narrow round-claim arbitration: only the
    /// <c>UX_matching_attempts_round_claim</c> partial-unique violation maps
    /// here. Any other 23505 (attempt PK, reservation UNIQUE, unexpected)
    /// stays loud. Never a generic dependency failure.
    /// </summary>
    internal static bool IsRoundClaimConflict(Exception ex)
    {
        var pg = FindPostgresException(ex);
        return pg is not null &&
            string.Equals(pg.SqlState, PostgresErrorCodes.UniqueViolation, StringComparison.Ordinal) &&
            string.Equals(pg.ConstraintName, MatchingDbContext.RoundClaimIndexName, StringComparison.Ordinal);
    }

    private static readonly HashSet<string> DependencySqlStates = new(StringComparer.Ordinal)
    {
        PostgresErrorCodes.ConnectionException,
        PostgresErrorCodes.SqlClientUnableToEstablishSqlConnection,
        PostgresErrorCodes.ConnectionDoesNotExist,
        PostgresErrorCodes.SqlServerRejectedEstablishmentOfSqlConnection,
        PostgresErrorCodes.ConnectionFailure,
        PostgresErrorCodes.TransactionResolutionUnknown,
        PostgresErrorCodes.AdminShutdown,
        PostgresErrorCodes.CrashShutdown,
        PostgresErrorCodes.CannotConnectNow,
        PostgresErrorCodes.QueryCanceled,
    };

    internal static bool IsConnectionFailure(Exception ex) => IsConnectionFailure(ex, default);

    internal static bool IsConnectionFailure(Exception ex, CancellationToken ct)
    {
        var current = ex;
        var sawNpgsql = false;
        while (current is not null)
        {
            if (current is PostgresException pg)
            {
                if (DependencySqlStates.Contains(pg.SqlState ?? string.Empty) &&
                    !(string.Equals(pg.SqlState, PostgresErrorCodes.QueryCanceled, StringComparison.Ordinal) &&
                      ct.IsCancellationRequested))
                    return true;
                return false;
            }

            if (current is NpgsqlException)
                sawNpgsql = true;
            if (current is TimeoutException && current.GetType() == typeof(TimeoutException))
                sawNpgsql = true;
            current = current.InnerException;
        }

        return sawNpgsql;
    }

    internal static bool IsCallerCanceledQuery(Exception ex, CancellationToken ct) =>
        ct.IsCancellationRequested &&
        string.Equals(FindPostgresException(ex)?.SqlState, PostgresErrorCodes.QueryCanceled, StringComparison.Ordinal);

    private static PostgresException? FindPostgresException(Exception ex)
    {
        var current = ex;
        while (current is not null)
        {
            if (current is PostgresException pg)
                return pg;
            current = current.InnerException;
        }

        return null;
    }
}
