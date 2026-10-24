using System.Globalization;
using System.Text.Json;
using Matching.Domain;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Npgsql;

namespace Matching.Application;

/// <summary>
/// Slice-2 application service: the first production caller of the Slice-1
/// discovery pipeline. Converges one logical <c>(tripId, matchingRound)</c>
/// to exactly one frozen candidate snapshot and one stable READY attempt
/// sequence (RHI-009), without performing Driver reservation or any
/// W6/W7/W8 behavior.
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
    /// Loads the existing durable round or computes, atomically persists,
    /// and returns the canonical round. Only a complete
    /// <see cref="DiscoveryOutcome.Discovered"/> result may become a
    /// persisted round. <c>Incomplete</c>, pre-persistence
    /// <c>DependencyUnavailable</c>, validation failure, and caller
    /// cancellation write nothing on their path; a dependency failure around
    /// commit observation or canonical reload instead leaves the durable
    /// effect unknown (retry the SAME logical command, which converges to
    /// the persisted winner when one exists).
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

        // Fast replay path: an existing round owns this identity. No Redis,
        // no clock read, no policy read, no GUID minting before this lookup.
        var replay = await LoadCanonicalAsync(tripId, matchingRound, ct).ConfigureAwait(false);
        if (replay is not null)
            return replay;

        // First-computation flow: ONE frozen evaluatedAt, current server
        // policy, bounded discovery (BEFORE any persistence transaction).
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
                // Conservative Slice-1 N1/N2 contract: a truncated scan must
                // not become the canonical round. Zero durable effect.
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

        // Mint one reservationId per logical attempt. A GUID minted here has
        // no system identity until commit: if this transaction rolls back it
        // is abandoned; if commit succeeds but the response is lost, replay
        // loads the persisted GUID.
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
            // Loser convergence: the losing transaction/graph is already
            // rolled back and discarded by PersistAtomicallyAsync (context
            // disposed). Reload the winner with clean DB state and return it.
            var winner = await LoadCanonicalAsync(tripId, matchingRound, ct).ConfigureAwait(false);
            if (winner is null)
                throw new InvalidOperationException(
                    "Matching round identity conflict without a persisted winner; refusing to fabricate a round.", ex);
            return winner;
        }
        catch (DbUpdateException ex) when (IsCallerCanceledQuery(ex, ct))
        {
            // Server observed query cancellation while the caller already
            // canceled: caller-cancellation semantics win over any dependency
            // mapping. Never a dependency outcome.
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
            // EF execution-strategy wrapper around a dependency-class failure
            // (explicit allowlist only: no bug-class server error inside).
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
    /// Explicitly ordinal-ordered load with invariant validation. Contradictory
    /// durable state fails loudly; it is never silently reordered into
    /// apparent validity.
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
            // Server observed query cancellation while the caller already
            // canceled: caller-cancellation semantics win over any dependency
            // mapping. Never a dependency outcome.
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (Exception ex) when (IsConnectionFailure(ex, ct))
        {
            // Explicit allowlist only: dependency-class SQLSTATEs (connection
            // lifecycle, shutdown/refusal, server-side timeout without caller
            // cancel) and client transport failures. Bug-class server errors
            // stay loud below. This also covers the EF execution-strategy
            // wrapper (InvalidOperationException) around a dependency failure.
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
    /// One short DB-local transaction: the round row, the frozen snapshot,
    /// and the ENTIRE initial READY attempt sequence commit atomically.
    /// Discovery already happened before this transaction opened; the
    /// transaction is never held across Redis/network I/O.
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

        // A failure here rolls back the whole graph on dispose: no valid
        // committed state ever holds a round with half-written attempts, or
        // attempts without their canonical round/snapshot.
        await db.SaveChangesAsync(ct).ConfigureAwait(false);
        await RoundAdmission.SerializeAsync(db, snapshot.TripId, ct);
        if (await RoundAdmission.HasOtherRoundAsync(db, snapshot.TripId, snapshot.MatchingRound, ct))
            throw new ReplacementAdmissionRequiredException();
        await tx.CommitAsync(ct).ConfigureAwait(false);
    }

    /// <summary>
    /// Narrow unique-violation arbitration: only the round-identity PK
    /// conflict converges to the winner. Any other 23505 (attempt PK bug,
    /// reservationId collision, unexpected) stays loud. A 23505 is never
    /// broadly treated as a duplicate round, and 23505 is never a generic
    /// dependency failure (it is excluded from the dependency allowlist).
    /// Checked BEFORE generic dependency handling by catch order.
    /// </summary>
    internal static bool IsRoundIdentityConflict(DbUpdateException ex)
    {
        var pg = FindPostgresException(ex);
        return pg is not null &&
            string.Equals(pg.SqlState, PostgresErrorCodes.UniqueViolation, StringComparison.Ordinal) &&
            string.Equals(pg.ConstraintName, MatchingDbContext.RoundPkName, StringComparison.Ordinal);
    }

    /// <summary>
    /// Explicit dependency/unavailability SQLSTATE allowlist (W5 Slice-2 taxonomy).
    /// Only these server-reported states map to <c>DependencyUnavailable</c>:
    /// connection-lifecycle failures (08000/08001/08003/08004/08006),
    /// transaction-resolution-unknown (08007), server shutdown/refusal
    /// (57P01/57P02/57P03), and server-side query cancellation (57014) when
    /// the caller did NOT cancel. Every other server-reported class stays
    /// loud: constraint/schema/data/programming states (23505/42P01/23502/
    /// 23503/23514/22001), protocol violations (08P01), and transient-marked
    /// driver classes such as deadlock/serialization failure (never collapsed
    /// into this business outcome via <c>IsTransient</c>). Classification is
    /// by stable <c>SqlState</c> only, never by message text.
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
    /// Narrow connection/dependency classification. A <see cref="PostgresException"/>
    /// is a dependency outage ONLY for the explicit allowlist above; any other
    /// server error (SQL/programming/bug class) stays loud. Client-side
    /// transport failures (<see cref="NpgsqlException"/> without a server error
    /// inside, exact-type <see cref="TimeoutException"/>) map to dependency.
    /// Caller cancellation wins over server-side query cancellation: 57014
    /// observed while the caller already canceled is NOT a dependency outcome
    /// (call sites rethrow cancellation instead).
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
    /// Server observed query cancellation (57014) while the caller already
    /// canceled: caller-cancellation semantics win. Call sites check this
    /// before generic dependency handling and rethrow cancellation.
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

    // Snapshot JSON document shape. ReservationId deliberately absent: it
    // lives in the ledger, and W6 must resume from the ledger, never
    // reconstruct identities from snapshot JSON.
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
