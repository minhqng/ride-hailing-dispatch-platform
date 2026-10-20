using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Microsoft.Extensions.Options;
using Npgsql;
using Trip.Infrastructure.Persistence;

namespace Trip.Infrastructure.Execution;

/// <summary>
/// Durable background drain for persisted cancellation cleanup obligations.
/// Cancellation already committed
/// ReleaseReservation/VoidAuthorization obligations into
/// <c>trip_cleanup_intents</c>; this worker is the only consumer.
///
/// Guarantees (docs/01 §6 canonical recovery semantics):
/// - Claims with a Postgres lease (SKIP LOCKED), so concurrent instances
///   acquire distinct current claims; expired leases are safely reclaimed.
/// - Re-dispatch never rekeys the downstream identity: Driver sees the exact
///   (driverId, tripId, reservationId) again, Payment sees the exact
///   <c>authorizationOperationKey</c> again — both converge idempotently,
///   so at-least-once delivery yields an effectively exactly-once effect.
/// - UNKNOWN outcomes stay unconfirmed: the obligation returns to Pending
///   with the attempt consumed and the same identity retried later.
/// - Completed records authoritative confirmation only
///   (Released/ReplayAlreadyReleased or Payment VOIDED). Stale/conflicting
///   business evidence becomes PermanentFailure diagnostics; rows are never
///   erased.
/// - Retryable outcomes wait durably before another claim. Exhausted work
///   remains unconfirmed and requires operator reconciliation.
/// </summary>
public sealed class TripCleanupExecutor : BackgroundService
{
    private readonly NpgsqlDataSource _dataSource;
    private readonly IDriverReleaseAuthority? _driverAuthority;
    private readonly IPaymentVoidAuthority? _paymentAuthority;
    private readonly TripCleanupExecutorOptions _options;
    private readonly ILogger<TripCleanupExecutor> _logger;
    private readonly string _workerId;

    public TripCleanupExecutor(
        NpgsqlDataSource dataSource,
        IServiceProvider authorityProvider,
        IOptions<TripCleanupExecutorOptions> options,
        ILogger<TripCleanupExecutor> logger)
    {
        _dataSource = dataSource;
        _driverAuthority = authorityProvider.GetService<IDriverReleaseAuthority>();
        _paymentAuthority = authorityProvider.GetService<IPaymentVoidAuthority>();
        _options = options.Value;
        _options.Validate();
        _logger = logger;
        _workerId = $"{Environment.MachineName}/{Guid.NewGuid():N}";
    }

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        if (_driverAuthority is null && _paymentAuthority is null)
        {
            _logger.LogWarning(
                "Trip cleanup executor is enabled but no cleanup transport is configured; obligations stay pending. Configure Cleanup:DriverBaseUrl and/or Cleanup:PaymentBaseUrl.");
        }

        try
        {
            using var timer = new PeriodicTimer(TimeSpan.FromSeconds(_options.PollIntervalSeconds));
            while (!stoppingToken.IsCancellationRequested)
            {
                try
                {
                    await RunOnceAsync(stoppingToken);
                }
                catch (Exception ex) when (!stoppingToken.IsCancellationRequested)
                {
                    _logger.LogError(ex, "Cleanup poll failed; durable obligations will be retried next poll.");
                }
                if (!await timer.WaitForNextTickAsync(stoppingToken)) break;
            }
        }
        catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
        {
            // Normal shutdown.
        }
    }

    /// <summary>
    /// One drain cycle: claim, dispatch every claimable obligation once and
    /// settle each verdict durably. Public so tests and operators can pump a
    /// single cycle deterministically.
    /// </summary>
    public async Task<TripCleanupDrainSummary> RunOnceAsync(CancellationToken cancellationToken)
    {
        var onlyKinds = new List<string>(2);
        if (_driverAuthority is not null) onlyKinds.Add(TripCleanupKinds.ReleaseReservation);
        if (_paymentAuthority is not null) onlyKinds.Add(TripCleanupKinds.VoidAuthorization);
        if (onlyKinds.Count == 0) return new(0, 0, 0, 0);

        var claims = await ClaimBatchAsync(onlyKinds, cancellationToken);
        var completed = 0;
        var permanent = 0;
        var retried = 0;
        foreach (var claim in claims)
        {
            try
            {
                var (verdictKind, reason) = await DispatchAsync(claim, cancellationToken);
                if (!await SettleAsync(claim, verdictKind, reason, cancellationToken)) continue;
                if (verdictKind == TripCleanupExecutionState.Completed) completed++;
                else if (verdictKind == TripCleanupExecutionState.PermanentFailure) permanent++;
                else retried++;
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                throw;
            }
            catch (Exception ex)
            {
                // Per-row faults never erase the claim or the obligation; the
                // row keeps its lease (or is reclaimed by the next cycle).
                _logger.LogError(ex,
                    "Cleanup execution of unchanged obligation {TripId}/{Kind}/{Identity} failed; leaser deadline will retry the same identity.",
                    claim.TripId, claim.Kind, claim.Identity);
            }
        }
        return new(claims.Count, completed, permanent, retried);
    }

    private async Task<List<TripCleanupClaim>> ClaimBatchAsync(
        IReadOnlyList<string> kinds, CancellationToken cancellationToken)
    {
        await using var connection = await _dataSource.OpenConnectionAsync(cancellationToken);
        // Crashes consume attempts too. Once their last lease expires, retain
        // the unknown obligation for operator reconciliation rather than retry forever.
        await using (var exhaust = connection.CreateCommand())
        {
            exhaust.CommandText = """
                UPDATE trip_cleanup_intents
                SET "ExecutorState" = 5, "ClaimedBy" = NULL, "ClaimExpiresUtc" = NULL,
                    "LastError" = COALESCE("LastError", 'Retry budget exhausted; outcome unconfirmed; operator reconciliation required.')
                WHERE "ExecutorState" IN (0, 1, 3) AND "AttemptCount" >= @max
                    AND ("ClaimExpiresUtc" IS NULL OR "ClaimExpiresUtc" < now());
                """;
            exhaust.Parameters.AddWithValue("max", _options.MaxAttempts);
            await exhaust.ExecuteNonQueryAsync(cancellationToken);
        }
        await using var command = connection.CreateCommand();
        command.CommandText = """
            UPDATE trip_cleanup_intents AS target
            SET "ExecutorState" = 1,
                "ClaimedBy" = @worker,
                "ClaimExpiresUtc" = now() + make_interval(secs => @leaseSeconds),
                "AttemptCount" = target."AttemptCount" + 1,
                "LastAttemptUtc" = now()
            FROM (
                SELECT s."TripId", s."Kind", s."Identity"
                FROM trip_cleanup_intents AS s
                WHERE (
                    -- Pending/RetryableFailure rows are the standing queue; an
                    -- Executing row becomes claimable again only once its
                    -- lease expired, so crashed workers release work to
                    -- whoever obtains the candidate row lock next).
                    s."ExecutorState" IN (0, 3)
                    OR (s."ExecutorState" = 1 AND s."ClaimExpiresUtc" < now())
                )
                AND (s."ClaimExpiresUtc" IS NULL OR s."ClaimExpiresUtc" < now())
                AND (s."Kind" = ANY(@kinds))
                AND s."AttemptCount" < @maxAttempts
                ORDER BY s."CreatedAt"
                LIMIT @batchSize
                FOR UPDATE SKIP LOCKED
            ) AS candidates
            WHERE target."TripId" = candidates."TripId"
                AND target."Kind" = candidates."Kind"
                AND target."Identity" = candidates."Identity"
            RETURNING target."TripId" AS "TripId",
                target."Kind" AS "Kind",
                target."Identity" AS "Identity",
                target."DriverId" AS "DriverId",
                target."MatchingRound" AS "MatchingRound",
                target."AttemptCount" AS "AttemptCount";
            """;
        command.Parameters.AddWithValue("worker", _workerId);
        command.Parameters.AddWithValue("leaseSeconds", _options.LeaseSeconds);
        command.Parameters.AddWithValue("maxAttempts", _options.MaxAttempts);
        command.Parameters.AddWithValue("batchSize", _options.ClaimBatchSize);
        command.Parameters.AddWithValue("kinds", NpgsqlTypes.NpgsqlDbType.Array | NpgsqlTypes.NpgsqlDbType.Text, kinds.ToArray());

        var claims = new List<TripCleanupClaim>();
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        while (await reader.ReadAsync(cancellationToken))
        {
            claims.Add(new TripCleanupClaim(
                reader.GetGuid(reader.GetOrdinal("TripId")),
                reader.GetString(reader.GetOrdinal("Kind")),
                reader.GetString(reader.GetOrdinal("Identity")),
                reader.IsDBNull(reader.GetOrdinal("DriverId")) ? null : reader.GetString(reader.GetOrdinal("DriverId")),
                reader.GetInt32(reader.GetOrdinal("MatchingRound")),
                reader.GetInt32(reader.GetOrdinal("AttemptCount"))));
        }
        _logger.LogInformation(
            "Claimed {Count} cleanup obligations (worker {WorkerId}).", claims.Count, _workerId);
        return claims;
    }

    private async Task<(TripCleanupExecutionState settleState, string? reason)> DispatchAsync(
        TripCleanupClaim claim, CancellationToken cancellationToken)
    {
        if (claim.Kind == TripCleanupKinds.ReleaseReservation)
        {
            if (claim.DriverId is null || !Guid.TryParse(claim.Identity, out var reservationId))
                return (TripCleanupExecutionState.PermanentFailure, "Obligation lineage incomplete; identity is not a reservation id.");

            var verdict = await _driverAuthority!.ReleaseAsync(
                new DriverReleaseInvocation(claim.DriverId, claim.TripId, reservationId), cancellationToken);
            return verdict switch
            {
                DriverReleaseVerdict.Released => (TripCleanupExecutionState.Completed, null),
                DriverReleaseVerdict.ReplayAlreadyReleased => (TripCleanupExecutionState.Completed, null),
                DriverReleaseVerdict.StaleReservationConflict stale => (TripCleanupExecutionState.PermanentFailure, $"StaleReservationConflict: {stale.Reason}"),
                DriverReleaseVerdict.NotFound => (TripCleanupExecutionState.PermanentFailure, "DriverNotFound: no driver row for this identity."),
                DriverReleaseVerdict.NotApplicable na => (TripCleanupExecutionState.PermanentFailure, $"NotApplicable: {na.Reason}"),
                DriverReleaseVerdict.ValidationFailure failing => (TripCleanupExecutionState.PermanentFailure, $"ValidationFailure: {failing.Reason}"),
                DriverReleaseVerdict.Unknown unknown => (TripCleanupExecutionState.RetryableFailure, $"Unknown driver commit; retrying same identity ({unknown.Reason})"),
                _ => (TripCleanupExecutionState.RetryableFailure, "Unmapped driver verdict; retrying same identity.")
            };
        }

        if (claim.Kind == TripCleanupKinds.VoidAuthorization)
        {
            var fare = await ReadFareAsync(claim.TripId, cancellationToken);
            if (fare is null)
                return (TripCleanupExecutionState.PermanentFailure, "Trip fare snapshot missing; void authority invocation cannot be constructed.");

            var verdict = await _paymentAuthority!.VoidAsync(
                new PaymentVoidInvocation(claim.Identity, claim.TripId, fare.Value.AmountMinor, fare.Value.Currency), cancellationToken);
            return verdict switch
            {
                PaymentVoidVerdict.Voided => (TripCleanupExecutionState.Completed, null),
                PaymentVoidVerdict.PermanentFailure permanent => (TripCleanupExecutionState.PermanentFailure, $"Payment: {permanent.Reason}"),
                PaymentVoidVerdict.TransientFailure transient => (TripCleanupExecutionState.RetryableFailure, $"Payment transient: {transient.Reason}"),
                PaymentVoidVerdict.Unknown unknown => (TripCleanupExecutionState.RetryableFailure, $"Payment outcome unknown; retrying same operation key ({unknown.Reason})"),
                _ => (TripCleanupExecutionState.RetryableFailure, "Unmapped payment verdict; retrying same operation key.")
            };
        }

        return (TripCleanupExecutionState.PermanentFailure, $"Unknown obligation kind '{claim.Kind}'.");
    }

    private async Task<(long AmountMinor, string Currency)?> ReadFareAsync(Guid tripId, CancellationToken cancellationToken)
    {
        await using var connection = await _dataSource.OpenConnectionAsync(cancellationToken);
        await using var command = connection.CreateCommand();
        command.CommandText = """SELECT fare_amount_minor, fare_currency FROM trips WHERE trip_id = @tripId;""";
        command.Parameters.AddWithValue("tripId", tripId);
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        if (!await reader.ReadAsync(cancellationToken)) return null;
        return reader.IsDBNull(0) || reader.IsDBNull(1)
            ? null
            : (reader.GetInt64(0), reader.GetString(1));
    }

    private async Task<bool> SettleAsync(
        TripCleanupClaim claim, TripCleanupExecutionState state, string? reason, CancellationToken cancellationToken)
    {
        if (state == TripCleanupExecutionState.RetryableFailure && claim.AttemptCount >= _options.MaxAttempts)
            state = TripCleanupExecutionState.Exhausted;
        await using var connection = await _dataSource.OpenConnectionAsync(cancellationToken);
        await using var command = connection.CreateCommand();
        command.CommandText = state is TripCleanupExecutionState.Completed or TripCleanupExecutionState.PermanentFailure
            ? """
                UPDATE trip_cleanup_intents
                SET "ExecutorState" = @state,
                    "CompletedUtc" = CASE WHEN @state = 2 THEN now() ELSE NULL END,
                    "ClaimedBy" = NULL,
                    "ClaimExpiresUtc" = NULL,
                    "LastError" = @reason
                WHERE "TripId" = @tripId AND "Kind" = @kind AND "Identity" = @identity
                    AND "ExecutorState" = 1 AND "ClaimedBy" = @worker AND "AttemptCount" = @attempt;
                """
            : """
                UPDATE trip_cleanup_intents
                SET "ExecutorState" = CASE WHEN @state = 5 THEN 5 ELSE 0 END,
                    "ClaimedBy" = NULL,
                    "ClaimExpiresUtc" = CASE WHEN @state = 5 THEN NULL ELSE now() + make_interval(secs => @retryDelay) END,
                    "LastError" = @reason
                WHERE "TripId" = @tripId AND "Kind" = @kind AND "Identity" = @identity
                    AND "ExecutorState" = 1 AND "ClaimedBy" = @worker AND "AttemptCount" = @attempt;
                """;
        command.Parameters.AddWithValue("state", (int)state);
        command.Parameters.AddWithValue("reason", reason is null ? DBNull.Value : (object)reason[..Math.Min(reason.Length, 512)]);
        command.Parameters.AddWithValue("worker", _workerId);
        command.Parameters.AddWithValue("attempt", claim.AttemptCount);
        command.Parameters.AddWithValue("retryDelay", _options.RetryDelaySeconds);
        command.Parameters.AddWithValue("tripId", claim.TripId);
        command.Parameters.AddWithValue("kind", claim.Kind);
        command.Parameters.AddWithValue("identity", claim.Identity);
        var affected = await command.ExecuteNonQueryAsync(cancellationToken);
        if (affected != 1)
        {
            // The obligation is somewhere else meanwhile (lease reclaim). The
            // next cycle re-derives the outcome with the idempotent authority.
            _logger.LogWarning(
                "Cleanup settle for {TripId}/{Kind}/{Identity} touched {Affected} rows; at-least-once remains.",
                claim.TripId, claim.Kind, claim.Identity, affected);
        }
        return affected == 1;
    }
}

/// <summary>Static obligation kinds (never reword; they are durable IDs).</summary>
public static class TripCleanupKinds
{
    public const string ReleaseReservation = "ReleaseReservation";
    public const string VoidAuthorization = "VoidAuthorization";
}

public sealed record TripCleanupClaim(
    Guid TripId, string Kind, string Identity, string? DriverId, int MatchingRound, int AttemptCount);

public sealed class TripCleanupExecutorOptions
{
    public bool Enabled { get; set; }
    public int PollIntervalSeconds { get; set; } = 30;
    public int LeaseSeconds { get; set; } = 300;
    public int ClaimBatchSize { get; set; } = 10;
    public int MaxAttempts { get; set; } = 6;
    public int RetryDelaySeconds { get; set; } = 30;

    /// <summary>
    /// Base address of the Driver service release transport. Null (default):
    /// the executor runs but never claims ReleaseReservation obligations.
    /// </summary>
    public string? DriverBaseUrl { get; set; }

    /// <summary>
    /// Bearer credential the Driver service validates (TokenRuntime
    /// dependency). No static development header or fake identity is built
    /// in; when null no Authorization header is sent and the Driver side
    /// rejects the call as unauthenticated.
    /// </summary>
    public string? DriverBearerToken { get; set; }

    /// <summary>
    /// Base address of the Payment service void transport. Null (default): the
    /// executor runs but never claims VoidAuthorization obligations, which
    /// stay visibly pending while the production Payment-owned void surface
    /// does not exist yet.
    /// </summary>
    public string? PaymentBaseUrl { get; set; }

    public void Validate()
    {
        ArgumentOutOfRangeException.ThrowIfLessThan(PollIntervalSeconds, 1);
        ArgumentOutOfRangeException.ThrowIfLessThan(LeaseSeconds, 1);
        ArgumentOutOfRangeException.ThrowIfLessThan(ClaimBatchSize, 1);
        ArgumentOutOfRangeException.ThrowIfLessThan(MaxAttempts, 1);
        ArgumentOutOfRangeException.ThrowIfLessThan(RetryDelaySeconds, 0);
    }
}
