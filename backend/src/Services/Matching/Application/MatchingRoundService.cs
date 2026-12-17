using System.Globalization;
using System.Text.Json;
using Matching.Domain;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Npgsql;

namespace Matching.Application;

/// <summary>
/// Converges one logical <c>(tripId, matchingRound)</c> to exactly one frozen candidate snapshot
/// and one stable READY attempt sequence. Performs no Driver reservation.
/// </summary>
public sealed class MatchingRoundService
{
    private static readonly JsonSerializerOptions SnapshotJsonOptions = new(JsonSerializerDefaults.Web);

    private readonly DbContextOptions<MatchingDbContext> _dbOptions;
    private readonly ICandidateDiscoverySource _discovery;
    private readonly MatchingPolicy _policy;
    private readonly TimeProvider _clock;
    private readonly Func<Guid> _newReservationId;

    public MatchingRoundService(
        DbContextOptions<MatchingDbContext> dbOptions,
        ICandidateDiscoverySource discovery,
        MatchingPolicy policy,
        TimeProvider clock,
        Func<Guid>? reservationIdFactory = null)
    {
        _dbOptions = dbOptions ?? throw new ArgumentNullException(nameof(dbOptions));
        _discovery = discovery ?? throw new ArgumentNullException(nameof(discovery));
        _policy = policy ?? throw new ArgumentNullException(nameof(policy));
        _clock = clock ?? throw new ArgumentNullException(nameof(clock));
        _newReservationId = reservationIdFactory ?? Guid.NewGuid;
    }

    /// <summary>
    /// Loads the existing durable round, or computes, atomically persists and returns it. Only a
    /// complete discovery result becomes a round; Incomplete, pre-persistence dependency failure,
    /// validation failure and cancellation write nothing. A failure around commit or reload
    /// leaves the effect unknown: retry the same command, which converges to the persisted winner.
    /// </summary>
    public async Task<MatchingRoundOutcome> GetOrCreateAsync(
        Guid tripId,
        int matchingRound,
        double pickupLatitude,
        double pickupLongitude,
        CancellationToken ct = default)
    {
        if (tripId == Guid.Empty)
            return new MatchingRoundOutcome.ValidationFailure("tripId must be non-empty.");
        if (matchingRound < 0)
            return new MatchingRoundOutcome.ValidationFailure("matchingRound must be non-negative.");
        if (!IsValidPickup(pickupLatitude, pickupLongitude, out var pickupReason))
            return new MatchingRoundOutcome.ValidationFailure(pickupReason);

        ct.ThrowIfCancellationRequested();

        // Replay path: an existing round owns this identity; no Redis, clock or GUID minting.
        var replay = await LoadCanonicalAsync(tripId, matchingRound, ct).ConfigureAwait(false);
        if (replay is not null)
            return replay;

        // First computation: one frozen evaluatedAt, current policy, discovery before any transaction.
        var evaluatedAt = _clock.GetUtcNow().UtcDateTime;
        DiscoveryOutcome discovery;
        try
        {
            discovery = await _discovery
                .DiscoverAsync(pickupLatitude, pickupLongitude, _policy, evaluatedAt, ct)
                .ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
            throw;
        }

        switch (discovery)
        {
            case DiscoveryOutcome.Incomplete incomplete:
                // A truncated scan must not become the canonical round.
                return new MatchingRoundOutcome.DiscoveryIncomplete(incomplete.ScannedMembers);
            case DiscoveryOutcome.DependencyUnavailable unavailable:
                return new MatchingRoundOutcome.DependencyUnavailable(unavailable.Reason);
            case DiscoveryOutcome.Discovered:
                break;
            default:
                throw new InvalidOperationException("Unknown discovery outcome; refusing to persist.");
        }

        var discovered = (DiscoveryOutcome.Discovered)discovery;
        var computed = MatchingComputation.Compute(discovered.Candidates, discovered.CorruptExcluded, _policy, evaluatedAt);
        var snapshot = MatchingRoundSnapshot.Create(tripId, matchingRound, _policy, evaluatedAt, computed.Ranked);

        // One reservationId per logical attempt. It has no identity until commit; on a lost
        // response, replay loads the persisted GUID.
        var reservationIds = new List<Guid>(snapshot.Candidates.Count);
        for (var i = 0; i < snapshot.Candidates.Count; i++)
            reservationIds.Add(_newReservationId());

        if (reservationIds.Distinct().Count() != reservationIds.Count)
            throw new InvalidOperationException("Minted reservation ids must be distinct within one round proposal.");

        try
        {
            await PersistAtomicallyAsync(snapshot, reservationIds, ct).ConfigureAwait(false);
        }
        catch (ReplacementAdmissionRequiredException)
        {
            return new MatchingRoundOutcome.ValidationFailure("replacement-requires-trip-authority");
        }
        catch (DbUpdateException ex) when (IsRoundIdentityConflict(ex))
        {
            // Loser convergence: the losing graph is already rolled back; reload the winner.
            var winner = await LoadCanonicalAsync(tripId, matchingRound, ct).ConfigureAwait(false);
            if (winner is null)
                throw new InvalidOperationException(
                    "Matching round identity conflict without a persisted winner; refusing to fabricate a round.", ex);
            return winner;
        }
        catch (DbUpdateException ex) when (IsCallerCanceledQuery(ex, ct))
        {
            // Caller cancellation wins over a server-side query cancellation.
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (DbUpdateException ex) when (IsConnectionFailure(ex, ct))
        {
            return new MatchingRoundOutcome.DependencyUnavailable("degraded:matching-db-unavailable");
        }
        catch (NpgsqlException ex) when (IsConnectionFailure(ex, ct))
        {
            return new MatchingRoundOutcome.DependencyUnavailable("degraded:matching-db-unavailable");
        }
        catch (InvalidOperationException ex) when (IsConnectionFailure(ex, ct))
        {
            // EF execution-strategy wrapper around a dependency-class failure.
            return new MatchingRoundOutcome.DependencyUnavailable("degraded:matching-db-unavailable");
        }

        var persisted = await LoadCanonicalAsync(tripId, matchingRound, ct).ConfigureAwait(false);
        if (persisted is null)
            throw new InvalidOperationException("Matching round commit succeeded but the round cannot be reloaded.");
        return persisted;
    }

    private static bool IsValidPickup(double latitude, double longitude, out string reason)
    {
        if (double.IsNaN(latitude) || double.IsInfinity(latitude) ||
            double.IsNaN(longitude) || double.IsInfinity(longitude))
        {
            reason = "Pickup coordinates must be finite.";
            return false;
        }

        if (latitude is < -90 or > 90)
        {
            reason = $"Latitude must be in [-90, 90]; was {latitude.ToString("R", CultureInfo.InvariantCulture)}.";
            return false;
        }

        if (longitude is < -180 or > 180)
        {
            reason = $"Longitude must be in [-180, 180]; was {longitude.ToString("R", CultureInfo.InvariantCulture)}.";
            return false;
        }

        reason = string.Empty;
        return true;
    }

    /// <summary>
    /// Ordinal-ordered load with invariant validation. Contradictory durable state fails loudly.
    /// </summary>
    private async Task<MatchingRoundOutcome?> LoadCanonicalAsync(
        Guid tripId,
        int matchingRound,
        CancellationToken ct)
    {
        try
        {
            await using var db = new MatchingDbContext(_dbOptions);
            await using var read = await db.Database.BeginTransactionAsync(System.Data.IsolationLevel.RepeatableRead, ct);
            var round = await db.MatchingRounds
                .AsNoTracking()
                .SingleOrDefaultAsync(r => r.TripId == tripId && r.MatchingRound == matchingRound, ct)
                .ConfigureAwait(false);
            if (round is null)
                return null;

            var attempts = await db.MatchingAttempts
                .AsNoTracking()
                .Where(a => a.TripId == tripId && a.MatchingRound == matchingRound)
                .OrderBy(a => a.Ordinal)
                .ToListAsync(ct)
                .ConfigureAwait(false);

            ValidateDenseOrdinals(attempts);
            if (round.Progressive)
                await ProgressiveLedgerValidator.ValidateAsync(db, round, attempts, ct);
            else
            {
                var snapshot = ParseSnapshot(round.SnapshotJson);
                ValidateSnapshotLedgerCoherence(snapshot, attempts);
            }

            return new MatchingRoundOutcome.CanonicalRound(
                round.TripId,
                round.MatchingRound,
                round.Status,
                round.RankingConfigVersion,
                DateTime.SpecifyKind(round.EvaluatedAt, DateTimeKind.Utc),
                round.RadiusMeters,
                round.CandidateBudget,
                round.FreshnessThresholdSeconds,
                round.RequiredCapability,
                attempts.Select(a => new MatchingAttemptView(a.Ordinal, a.DriverId, a.ReservationId, a.ObservedDriverVersion)).ToList());
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch (Exception ex) when (IsCallerCanceledQuery(ex, ct))
        {
            // Caller cancellation wins over a server-side query cancellation.
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (Exception ex) when (IsConnectionFailure(ex, ct))
        {
            // Only dependency-class SQLSTATEs and client transport failures (including the EF
            // execution-strategy wrapper) map to a dependency outcome; bug-class errors stay loud.
            return new MatchingRoundOutcome.DependencyUnavailable("degraded:matching-db-unavailable");
        }
        catch (InvalidOperationException)
        {
            // Invariant violation or EF cardinality failure: loud by design.
            throw;
        }
    }

    private static void ValidateDenseOrdinals(IReadOnlyList<MatchingAttemptRecord> attempts)
    {
        for (var i = 0; i < attempts.Count; i++)
        {
            if (attempts[i].Ordinal != i)
                throw new InvalidOperationException(
                    $"Matching attempt ledger for ({attempts[i].TripId}, {attempts[i].MatchingRound}) is not dense 0..N-1; refusing to reorder contradictory state.");
        }
    }

    private static MatchingRoundSnapshotDocument ParseSnapshot(string snapshotJson)
    {
        try
        {
            return JsonSerializer.Deserialize<MatchingRoundSnapshotDocument>(snapshotJson, SnapshotJsonOptions)
                ?? throw new InvalidOperationException("Persisted matching snapshot is empty; refusing to use it.");
        }
        catch (JsonException ex)
        {
            throw new InvalidOperationException("Persisted matching snapshot is not valid JSON.", ex);
        }
    }

    private static void ValidateSnapshotLedgerCoherence(
        MatchingRoundSnapshotDocument snapshot,
        IReadOnlyList<MatchingAttemptRecord> attempts)
    {
        if (snapshot.Candidates.Count != attempts.Count)
            throw new InvalidOperationException("Persisted snapshot/ledger size mismatch; refusing to use contradictory state.");

        for (var i = 0; i < attempts.Count; i++)
        {
            var s = snapshot.Candidates[i];
            var a = attempts[i];
            if (s.Ordinal != a.Ordinal ||
                !string.Equals(s.DriverId, a.DriverId, StringComparison.Ordinal) ||
                s.ObservedDriverVersion != a.ObservedDriverVersion)
                throw new InvalidOperationException(
                    $"Persisted snapshot/ledger mismatch at ordinal {i}; refusing to use contradictory state.");
        }
    }

    /// <summary>
    /// One short DB-local transaction: round row, frozen snapshot and the entire READY attempt
    /// sequence commit atomically. Never held across Redis or network I/O.
    /// </summary>
    private async Task PersistAtomicallyAsync(
        MatchingRoundSnapshot snapshot,
        IReadOnlyList<Guid> reservationIds,
        CancellationToken ct)
    {
        var snapshotJson = JsonSerializer.Serialize(
            MatchingRoundSnapshotDocument.FromSnapshot(snapshot), SnapshotJsonOptions);

        await using var db = new MatchingDbContext(_dbOptions);
        await using var tx = await db.Database.BeginTransactionAsync(ct).ConfigureAwait(false);

        db.MatchingRounds.Add(MatchingRoundRecord.Create(
            snapshot.TripId,
            snapshot.MatchingRound,
            snapshot.RankingConfigVersion,
            snapshot.EvaluatedAtUtc,
            snapshot.RadiusMeters,
            snapshot.CandidateBudget,
            snapshot.FreshnessThresholdSeconds,
            snapshot.RequiredCapability,
            snapshotJson,
            snapshot.EvaluatedAtUtc));

        for (var i = 0; i < snapshot.Candidates.Count; i++)
        {
            var c = snapshot.Candidates[i];
            db.MatchingAttempts.Add(MatchingAttemptRecord.Create(
                snapshot.TripId,
                snapshot.MatchingRound,
                c.Ordinal,
                c.DriverId,
                reservationIds[i],
                c.ObservedDriverVersion,
                snapshot.EvaluatedAtUtc));
        }

        // A failure rolls back the whole graph on dispose, so no round exists with partial attempts.
        await db.SaveChangesAsync(ct).ConfigureAwait(false);
        await RoundAdmission.SerializeAsync(db, snapshot.TripId, ct);
        if (await RoundAdmission.HasOtherRoundAsync(db, snapshot.TripId, snapshot.MatchingRound, ct))
            throw new ReplacementAdmissionRequiredException();
        await tx.CommitAsync(ct).ConfigureAwait(false);
    }

    /// <summary>
    /// Only the round-identity PK conflict converges to the winner. Any other 23505 stays loud and
    /// is never a dependency failure.
    /// </summary>
    internal static bool IsRoundIdentityConflict(DbUpdateException ex)
    {
        var pg = FindPostgresException(ex);
        return pg is not null &&
            string.Equals(pg.SqlState, PostgresErrorCodes.UniqueViolation, StringComparison.Ordinal) &&
            string.Equals(pg.ConstraintName, MatchingDbContext.RoundPkName, StringComparison.Ordinal);
    }

    /// <summary>
    /// Explicit dependency SQLSTATE allowlist: connection lifecycle (08000/08001/08003/08004/
    /// 08006), unknown transaction resolution (08007), shutdown/refusal (57P01/57P02/57P03) and
    /// server-side query cancellation (57014) when the caller did not cancel. Everything else
    /// (constraint, schema, data, protocol, deadlock/serialization) stays loud. Classification is
    /// by SqlState only, never message text.
    /// </summary>
    private static readonly HashSet<string> DependencySqlStates = new(StringComparer.Ordinal)
    {
        PostgresErrorCodes.ConnectionException, // 08000
        PostgresErrorCodes.SqlClientUnableToEstablishSqlConnection, // 08001
        PostgresErrorCodes.ConnectionDoesNotExist, // 08003
        PostgresErrorCodes.SqlServerRejectedEstablishmentOfSqlConnection, // 08004
        PostgresErrorCodes.ConnectionFailure, // 08006
        PostgresErrorCodes.TransactionResolutionUnknown, // 08007: resolution unknown, never definite rollback
        PostgresErrorCodes.AdminShutdown, // 57P01
        PostgresErrorCodes.CrashShutdown, // 57P02
        PostgresErrorCodes.CannotConnectNow, // 57P03
        PostgresErrorCodes.QueryCanceled, // 57014: only when the caller did not cancel (see below)
    };

    /// <summary>
    /// A <see cref="PostgresException"/> is a dependency outage only for the allowlist above.
    /// Client transport failures (<see cref="NpgsqlException"/> without a server error,
    /// exact-type <see cref="TimeoutException"/>) map to dependency. Caller cancellation wins over
    /// 57014.
    /// </summary>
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

    /// <summary>
    /// Server query cancellation (57014) while the caller already canceled; call sites rethrow
    /// cancellation instead of mapping a dependency outcome.
    /// </summary>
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

    // Snapshot JSON shape. ReservationId is deliberately absent: it lives in the ledger.
    private sealed record MatchingRoundSnapshotDocument(
        Guid TripId,
        int MatchingRound,
        string RankingConfigVersion,
        DateTime EvaluatedAt,
        double RadiusMeters,
        int CandidateBudget,
        double FreshnessThresholdSeconds,
        string? RequiredCapability,
        List<SnapshotCandidateDocument> Candidates)
    {
        public static MatchingRoundSnapshotDocument FromSnapshot(MatchingRoundSnapshot s) => new(
            s.TripId,
            s.MatchingRound,
            s.RankingConfigVersion,
            s.EvaluatedAtUtc,
            s.RadiusMeters,
            s.CandidateBudget,
            s.FreshnessThresholdSeconds,
            s.RequiredCapability,
            s.Candidates.Select(c => new SnapshotCandidateDocument(
                c.Ordinal, c.DriverId, c.DistanceMeters, c.ObservedDriverVersion,
                c.LocationCapturedAtUtc, c.Capability)).ToList());
    }

    private sealed record SnapshotCandidateDocument(
        int Ordinal,
        string DriverId,
        double DistanceMeters,
        int ObservedDriverVersion,
        DateTime LocationCapturedAt,
        string? Capability);
}
