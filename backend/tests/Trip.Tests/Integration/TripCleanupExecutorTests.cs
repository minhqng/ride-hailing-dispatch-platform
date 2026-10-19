using Trip.Infrastructure.Execution;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Integration;

// Cancellation cleanup executor proofs (W07 follow-up N16) against real
// PostgreSQL trip_cleanup_intents rows with scripted authority transports.
//
// Verified semantics: claim exclusivity under concurrency, replay
// exactly-once after a crash, UNKNOWN outcomes retried on the SAME identity,
// permanent rejections retained with diagnostics and never reclaimed,
// exhaustion paced instead of forgotten, lease expiry reclaim, per-row fault
// isolation inside a batch, and the void fare gate that never invents
// Payment truth from a missing snapshot.
[Collection(TripCleanupCollection.Name)]
public sealed class TripCleanupExecutorTests : IAsyncLifetime
{
    private readonly TripCleanupFixture _fixture;

    public TripCleanupExecutorTests(TripCleanupFixture fixture) => _fixture = fixture;

    // Deterministic isolation: a fresh wipe before each test — one test's
    // leftover rows can otherwise be claimed by a later test's drain cycle.
    public Task InitializeAsync() => _fixture.WipeCleanupDataAsync();

    public Task DisposeAsync() => Task.CompletedTask;

    private const string DriverPrefix = "cleanup-driver-";
    private const string RiderPrefix = "cleanup-rider-";
    private static readonly string ReleaseKind = TripCleanupKinds.ReleaseReservation;
    private static readonly string VoidKind = TripCleanupKinds.VoidAuthorization;

    [Fact]
    public async Task ReleasedVerdict_completes_the_obligation_and_stops_reclaiming_it()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        await _fixture.SeedCancelledTripRowAsync(tripId, RiderPrefix + "released", 185000, "VND");
        await _fixture.SeedIntentAsync(tripId, ReleaseKind, ReservationKey(reservationId),
            DriverPrefix + "released");
        var authority = new ScriptedDriverAuthority(new DriverReleaseVerdict.Released());
        var executor = _fixture.NewExecutor(driverAuthority: authority);

        var summary = await executor.RunOnceAsync(CancellationToken.None);

        Assert.Equal(new TripCleanupDrainSummary(1, 1, 0, 0), summary);
        Assert.Equal(1, authority.ReleasedCommits);
        var row = await LoadAsync(tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.Completed, row.ExecutorState);
        Assert.Equal(1, row.AttemptCount);
        Assert.Null(row.LastError);
        Assert.Null(row.ClaimedBy);
        Assert.NotNull(row.CompletedUtc);
        // A terminal Completed row is never claimed again.
        var second = await executor.RunOnceAsync(CancellationToken.None);
        Assert.Equal(0, second.Claimed);
    }

    [Fact]
    public async Task VoidedVerdict_completes_the_obligation_with_the_persisted_fare()
    {
        var tripId = Guid.NewGuid();
        const string authKey = "void-completes-auth-key";
        await _fixture.SeedCancelledTripRowAsync(tripId, RiderPrefix + "voiddone", 95000, "VND");
        await _fixture.SeedIntentAsync(tripId, VoidKind, authKey);
        var authority = new ScriptedPaymentAuthority(new PaymentVoidVerdict.Voided());
        var executor = _fixture.NewExecutor(paymentAuthority: authority);

        var first = await executor.RunOnceAsync(CancellationToken.None);
        var second = await executor.RunOnceAsync(CancellationToken.None);

        Assert.Equal(new TripCleanupDrainSummary(1, 1, 0, 0), first);
        Assert.Equal(0, second.Claimed);
        Assert.Single(authority.Calls);
        // The void identity is the persisted authorization operation key and
        // the fare snapshot comes from the trip row — never invented.
        Assert.Equal(authKey, authority.Calls[0].AuthorizationOperationKey);
        Assert.Equal(tripId, authority.Calls[0].TripId);
        Assert.Equal(95000, authority.Calls[0].AmountMinor);
        Assert.Equal("VND", authority.Calls[0].Currency);
        var row = await LoadRowAsync(tripId, VoidKind, authKey);
        Assert.Equal((int)TripCleanupExecutionState.Completed, row.ExecutorState);
    }

    [Fact]
    public async Task ReplayAlreadyReleased_settles_completion_without_inventing_a_new_commit()
    {
        // A previous executor run was lost after the Driver committed. The
        // at-least-once redelivery must converge through replay evidence only.
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        await _fixture.SeedCancelledTripRowAsync(tripId, RiderPrefix + "replay", 185000, "VND");
        await _fixture.SeedIntentAsync(tripId, ReleaseKind, ReservationKey(reservationId),
            DriverPrefix + "replay");
        var authority = new ScriptedDriverAuthority(new DriverReleaseVerdict.ReplayAlreadyReleased());
        var executor = _fixture.NewExecutor(driverAuthority: authority);

        var summary = await executor.RunOnceAsync(CancellationToken.None);

        Assert.Equal(new TripCleanupDrainSummary(1, 1, 0, 0), summary);
        Assert.Equal(0, authority.ReleasedCommits);
        var row = await LoadAsync(tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.Completed, row.ExecutorState);
        Assert.Null(row.LastError);
    }

    [Fact]
    public async Task Crash_before_verdict_retries_the_same_identity_after_lease_expiry()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        const string driverId = DriverPrefix + "crash";
        await _fixture.SeedCancelledTripRowAsync(tripId, RiderPrefix + "crash", 185000, "VND");
        await _fixture.SeedIntentAsync(tripId, ReleaseKind, ReservationKey(reservationId), driverId);
        // First delivery crashes the executor before any verdict (the Driver
        // may or may not have committed); the redelivery after restart meets
        // the Driver's replay evidence for the SAME identity fence.
        var authority = new ScriptedDriverAuthority(
            new DriverReleaseVerdict.ReplayAlreadyReleased())
        {
            CrashOnCall = 1,
        };
        var crashed = _fixture.NewExecutor(driverAuthority: authority);

        var crashedSummary = await crashed.RunOnceAsync(CancellationToken.None);
        Assert.Equal(new TripCleanupDrainSummary(1, 0, 0, 0), crashedSummary);
        var duringLease = await LoadAsync(tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.Executing, duringLease.ExecutorState);
        Assert.Equal(1, duringLease.AttemptCount);

        // Restart: a fresh worker instance with no memory reclaims the row
        // after the lease expires and settles the replay verdict; the
        // identity is re-dispatched unchanged, so the Driver's exactly-once
        // guard can observe the replay instead of a new release effect.
        await Task.Delay(1500);
        var restarted = _fixture.NewExecutor(driverAuthority: authority);
        var restartSummary = await restarted.RunOnceAsync(CancellationToken.None);
        Assert.Equal(new TripCleanupDrainSummary(1, 1, 0, 0), restartSummary);

        Assert.Equal(0, authority.ReleasedCommits);
        Assert.Equal(2, authority.Calls.Count);
        for (var call = 0; call < authority.Calls.Count; call++)
        {
            Assert.Equal(driverId, authority.Calls[call].DriverId);
            Assert.Equal(tripId, authority.Calls[call].TripId);
            Assert.Equal(reservationId, authority.Calls[call].ReservationId);
        }

        var row = await LoadAsync(tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.Completed, row.ExecutorState);
        Assert.Equal(2, row.AttemptCount);
        Assert.Null(row.LastError);
        Assert.NotNull(row.CompletedUtc);
    }

    [Fact]
    public async Task Concurrent_executors_never_claim_the_same_obligation()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        await _fixture.SeedCancelledTripRowAsync(tripId, RiderPrefix + "raceclaim", 185000, "VND");
        await _fixture.SeedIntentAsync(tripId, ReleaseKind, ReservationKey(reservationId),
            DriverPrefix + "raceclaim");
        var authority = new ScriptedDriverAuthority(new DriverReleaseVerdict.Released());
        // Two independent worker instances racing on the same database.
        var workerA = _fixture.NewExecutor(driverAuthority: authority);
        var workerB = _fixture.NewExecutor(driverAuthority: authority);

        var summaries = await Task.WhenAll(
            workerA.RunOnceAsync(CancellationToken.None),
            workerB.RunOnceAsync(CancellationToken.None));

        Assert.Single(summaries, s => s.Claimed == 1);
        Assert.Single(summaries, s => s.Claimed == 0);
        Assert.Equal(1, authority.ReleasedCommits);
        Assert.Single(authority.Calls);
        var row = await LoadAsync(tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.Completed, row.ExecutorState);
        Assert.Equal(1, row.AttemptCount);
    }

    [Fact]
    public async Task Expired_leases_are_reclaimed_by_another_worker()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        await _fixture.SeedCancelledTripRowAsync(tripId, RiderPrefix + "lease", 185000, "VND");
        await _fixture.SeedIntentAsync(tripId, ReleaseKind, ReservationKey(reservationId),
            DriverPrefix + "lease");
        var authority = new ScriptedDriverAuthority(new DriverReleaseVerdict.Released())
        {
            CrashOnCall = 1,
        };
        var crashedWorker = _fixture.NewExecutor(driverAuthority: authority);
        // The crashed worker locked the row and died before any verdict; the
        // lease is the only thing preventing the duplicate claim meanwhile.
        var crashedSummary = await crashedWorker.RunOnceAsync(CancellationToken.None);
        Assert.Equal(new TripCleanupDrainSummary(1, 0, 0, 0), crashedSummary);

        await Task.Delay(1500);
        var freshWorker = _fixture.NewExecutor(driverAuthority: authority);
        var reclaimSummary = await freshWorker.RunOnceAsync(CancellationToken.None);

        Assert.Equal(new TripCleanupDrainSummary(1, 1, 0, 0), reclaimSummary);
        Assert.Equal(1, authority.ReleasedCommits);
        var row = await LoadAsync(tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.Completed, row.ExecutorState);
        // The crashed worker consumed the first claim attempt.
        Assert.Equal(2, row.AttemptCount);
        Assert.Null(row.ClaimedBy);
    }

    [Fact]
    public async Task Unknown_outcomes_stay_pending_and_retry_the_same_identity()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        const string driverId = DriverPrefix + "unknown";
        await _fixture.SeedCancelledTripRowAsync(tripId, RiderPrefix + "unknown", 185000, "VND");
        await _fixture.SeedIntentAsync(tripId, ReleaseKind, ReservationKey(reservationId), driverId);
        var authority = new ScriptedDriverAuthority(
            new DriverReleaseVerdict.Unknown("Driver commit unobserved"),
            new DriverReleaseVerdict.Released());
        var executor = _fixture.NewExecutor(driverAuthority: authority);

        var first = await executor.RunOnceAsync(CancellationToken.None);
        Assert.Equal(new TripCleanupDrainSummary(1, 0, 0, 1), first);
        var afterUnknown = await LoadAsync(tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.Pending, afterUnknown.ExecutorState);
        Assert.Equal(1, afterUnknown.AttemptCount);
        Assert.Null(afterUnknown.ClaimedBy);
        Assert.Contains("Unknown", afterUnknown.LastError);
        Assert.Null(afterUnknown.CompletedUtc);

        var second = await executor.RunOnceAsync(CancellationToken.None);
        Assert.Equal(new TripCleanupDrainSummary(1, 1, 0, 0), second);
        var finalRow = await LoadAsync(tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.Completed, finalRow.ExecutorState);
        // Re-dispatch never re-keys the identity.
        Assert.All(authority.Calls, invocation =>
        {
            Assert.Equal(driverId, invocation.DriverId);
            Assert.Equal(tripId, invocation.TripId);
            Assert.Equal(reservationId, invocation.ReservationId);
        });
    }

    [Fact]
    public async Task Permanent_failures_are_retained_with_diagnostics_and_never_reclaimed()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        await _fixture.SeedCancelledTripRowAsync(tripId, RiderPrefix + "stale", 185000, "VND");
        await _fixture.SeedIntentAsync(tripId, ReleaseKind, ReservationKey(reservationId),
            DriverPrefix + "stale");
        var authority = new ScriptedDriverAuthority(
            new DriverReleaseVerdict.StaleReservationConflict("stale-reservation"));
        var executor = _fixture.NewExecutor(driverAuthority: authority);

        var summary = await executor.RunOnceAsync(CancellationToken.None);

        Assert.Equal(new TripCleanupDrainSummary(1, 0, 1, 0), summary);
        var row = await LoadAsync(tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.PermanentFailure, row.ExecutorState);
        Assert.Contains("stale-reservation", row.LastError);
        Assert.Equal(1, row.AttemptCount);
        Assert.Null(row.CompletedUtc);
        // A retained permanent failure is never claimed again by any cycle.
        var second = await executor.RunOnceAsync(CancellationToken.None);
        Assert.Equal(0, second.Claimed);
        var retained = await LoadAsync(tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.PermanentFailure, retained.ExecutorState);
    }

    [Fact]
    public async Task Driver_rejections_are_definitive_one_claim_no_retry_storm()
    {
        // NotFound, NotApplicable and ValidationFailure are definitive
        // business rejections: exactly one claim each, retained per-row
        // diagnostics, no retry churn. Three obligations share one batch.
        var scenarios = new[]
        {
            (Verdict: new DriverReleaseVerdict.NotFound() as DriverReleaseVerdict, Fragment: "NotFound"),
            (Verdict: new DriverReleaseVerdict.NotApplicable("not-reserved") as DriverReleaseVerdict, Fragment: "NotApplicable"),
            (Verdict: new DriverReleaseVerdict.ValidationFailure("blank tripId") as DriverReleaseVerdict, Fragment: "ValidationFailure"),
        };
        var seeded = new (Guid TripId, Guid ReservationId)[scenarios.Length];
        for (var index = 0; index < scenarios.Length; index++)
        {
            var tripId = Guid.NewGuid();
            var reservationId = Guid.NewGuid();
            await _fixture.SeedCancelledTripRowAsync(tripId, RiderPrefix + "rej" + index, 185000, "VND");
            await _fixture.SeedIntentAsync(tripId, ReleaseKind, ReservationKey(reservationId),
                DriverPrefix + "rej" + index);
            seeded[index] = (tripId, reservationId);
        }

        var authority = new ScriptedDriverAuthority(
            scenarios.Select(scenario => scenario.Verdict).ToArray());
        var executor = _fixture.NewExecutor(driverAuthority: authority);

        var summary = await executor.RunOnceAsync(CancellationToken.None);

        Assert.Equal(new TripCleanupDrainSummary(3, 0, 3, 0), summary);
        Assert.Equal(3, authority.Calls.Count);
        for (var index = 0; index < seeded.Length; index++)
        {
            var row = await LoadAsync(seeded[index].TripId, ReleaseKind, seeded[index].ReservationId);
            Assert.Equal((int)TripCleanupExecutionState.PermanentFailure, row.ExecutorState);
            Assert.Contains(scenarios[index].Fragment, row.LastError);
            Assert.Equal(1, row.AttemptCount);
        }
    }

    [Fact]
    public async Task Exhausted_retry_budget_retains_unknown_work_until_operator_reconciliation()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        await _fixture.SeedCancelledTripRowAsync(tripId, RiderPrefix + "budget", 185000, "VND");
        await _fixture.SeedIntentAsync(tripId, ReleaseKind, ReservationKey(reservationId), DriverPrefix + "budget");
        var authority = new ScriptedDriverAuthority(new DriverReleaseVerdict.Unknown("unconfirmed"));
        var worker = _fixture.NewExecutor(driverAuthority: authority, maxAttempts: 1);
        await worker.RunOnceAsync(CancellationToken.None);
        Assert.Equal(0, (await worker.RunOnceAsync(CancellationToken.None)).Claimed);
        var row = await LoadAsync(tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.Exhausted, row.ExecutorState);
        Assert.Equal(1, row.AttemptCount);
        Assert.Null(row.CompletedUtc);
        Assert.Single(authority.Calls);
    }
    [Fact]
    public async Task Missing_fare_snapshot_refuses_void_without_invoking_payment()
    {
        var tripId = Guid.NewGuid();
        const string authKey = "void-no-fare-auth-key";
        await _fixture.SeedCancelledTripRowWithoutFareAsync(tripId, RiderPrefix + "vfareless");
        await _fixture.SeedIntentAsync(tripId, VoidKind, authKey);
        var authority = new ScriptedPaymentAuthority(new PaymentVoidVerdict.Voided());
        var executor = _fixture.NewExecutor(paymentAuthority: authority);

        var summary = await executor.RunOnceAsync(CancellationToken.None);

        Assert.Equal(new TripCleanupDrainSummary(1, 0, 1, 0), summary);
        Assert.Empty(authority.Calls);
        var row = await LoadRowAsync(tripId, VoidKind, authKey);
        Assert.Equal((int)TripCleanupExecutionState.PermanentFailure, row.ExecutorState);
        Assert.Contains("fare snapshot missing", row.LastError);
    }

    [Fact]
    public async Task Unconfirmed_void_reconciles_stay_pending_and_keep_the_same_operation_key()
    {
        var tripId = Guid.NewGuid();
        const string authKey = "void-pending-auth-key";
        await _fixture.SeedCancelledTripRowAsync(tripId, RiderPrefix + "voidpending", 180000, "VND");
        await _fixture.SeedIntentAsync(tripId, VoidKind, authKey);
        var authority = new ScriptedPaymentAuthority(
            new PaymentVoidVerdict.Unknown("Payment reconciliation unavailable"),
            new PaymentVoidVerdict.Voided());
        var executor = _fixture.NewExecutor(paymentAuthority: authority);

        var first = await executor.RunOnceAsync(CancellationToken.None);
        Assert.Equal(new TripCleanupDrainSummary(1, 0, 0, 1), first);
        var afterWait = await LoadRowAsync(tripId, VoidKind, authKey);
        Assert.Equal((int)TripCleanupExecutionState.Pending, afterWait.ExecutorState);
        Assert.Equal(1, afterWait.AttemptCount);
        Assert.Contains("Payment reconciliation unavailable", afterWait.LastError);

        var second = await executor.RunOnceAsync(CancellationToken.None);
        Assert.Equal(new TripCleanupDrainSummary(1, 1, 0, 0), second);
        var row = await LoadRowAsync(tripId, VoidKind, authKey);
        Assert.Equal((int)TripCleanupExecutionState.Completed, row.ExecutorState);
        // Void retry never mints a new operation key.
        Assert.All(authority.Calls,
            invocation => Assert.Equal(authKey, invocation.AuthorizationOperationKey));
    }

    [Fact]
    public async Task Void_refusals_and_provider_reviews_never_invent_completion()
    {
        var rejectedTrip = Guid.NewGuid();
        const string rejectedKey = "void-rejected-auth-key";
        await _fixture.SeedCancelledTripRowAsync(rejectedTrip, RiderPrefix + "voidreject", 70000, "VND");
        await _fixture.SeedIntentAsync(rejectedTrip, VoidKind, rejectedKey);
        var reviewTrip = Guid.NewGuid();
        const string reviewKey = "void-review-auth-key";
        await _fixture.SeedCancelledTripRowAsync(reviewTrip, RiderPrefix + "voidreview", 71000, "VND");
        await _fixture.SeedIntentAsync(reviewTrip, VoidKind, reviewKey);

        var authority = new ScriptedPaymentAuthority(
            new PaymentVoidVerdict.PermanentFailure("PAYMENT_NOT_AUTHORIZED (wrong authorization identity)."),
            new PaymentVoidVerdict.TransientFailure("Payment provider state requires review."));
        var executor = _fixture.NewExecutor(paymentAuthority: authority);

        var summary = await executor.RunOnceAsync(CancellationToken.None);

        Assert.Equal(new TripCleanupDrainSummary(2, 0, 1, 1), summary);
        var rejected = await LoadRowAsync(rejectedTrip, VoidKind, rejectedKey);
        Assert.Equal((int)TripCleanupExecutionState.PermanentFailure, rejected.ExecutorState);
        Assert.Contains("PAYMENT_NOT_AUTHORIZED", rejected.LastError);
        Assert.Null(rejected.CompletedUtc);
        var review = await LoadRowAsync(reviewTrip, VoidKind, reviewKey);
        Assert.Equal((int)TripCleanupExecutionState.Pending, review.ExecutorState);
        Assert.Null(review.CompletedUtc);
        Assert.Equal(0, authority.VoidedEffects);
    }

    [Fact]
    public async Task Per_row_faults_keep_their_lease_and_do_not_block_the_batch()
    {
        var faultedTrip = Guid.NewGuid();
        var faultedReservation = Guid.NewGuid();
        var healthyTrip = Guid.NewGuid();
        var healthyReservation = Guid.NewGuid();
        await _fixture.SeedCancelledTripRowAsync(faultedTrip, RiderPrefix + "faultA", 185000, "VND");
        await _fixture.SeedIntentAsync(faultedTrip, ReleaseKind,
            ReservationKey(faultedReservation), DriverPrefix + "faultA");
        await _fixture.SeedCancelledTripRowAsync(healthyTrip, RiderPrefix + "faultB", 185000, "VND");
        await _fixture.SeedIntentAsync(healthyTrip, ReleaseKind,
            ReservationKey(healthyReservation), DriverPrefix + "faultB");

        var authority = new ScriptedDriverAuthority(
            new DriverReleaseVerdict.Released(), new DriverReleaseVerdict.Released())
        {
            CrashOnCall = 1,
        };
        var executor = _fixture.NewExecutor(driverAuthority: authority);

        var summary = await executor.RunOnceAsync(CancellationToken.None);
        Assert.Equal(new TripCleanupDrainSummary(2, 1, 0, 0), summary);

        var faulted = await LoadAsync(faultedTrip, ReleaseKind, faultedReservation);
        Assert.Equal((int)TripCleanupExecutionState.Executing, faulted.ExecutorState);
        var healthy = await LoadAsync(healthyTrip, ReleaseKind, healthyReservation);
        Assert.Equal((int)TripCleanupExecutionState.Completed, healthy.ExecutorState);

        // The faulted row's lease expires and the next cycle converges it.
        await Task.Delay(1500);
        var recovery = await executor.RunOnceAsync(CancellationToken.None);
        Assert.Equal(new TripCleanupDrainSummary(1, 1, 0, 0), recovery);
        var converged = await LoadAsync(faultedTrip, ReleaseKind, faultedReservation);
        Assert.Equal((int)TripCleanupExecutionState.Completed, converged.ExecutorState);
        Assert.Equal(2, authority.ReleasedCommits);
    }

    [Fact]
    public async Task Claim_batch_size_bounds_one_cycle_and_backlog_drains_over_cycles()
    {
        var firstTrip = Guid.NewGuid();
        var firstReservation = Guid.NewGuid();
        var secondTrip = Guid.NewGuid();
        var secondReservation = Guid.NewGuid();
        await _fixture.SeedCancelledTripRowAsync(firstTrip, RiderPrefix + "batch1", 185000, "VND");
        await _fixture.SeedIntentAsync(firstTrip, ReleaseKind,
            ReservationKey(firstReservation), DriverPrefix + "batch1");
        await _fixture.SeedCancelledTripRowAsync(secondTrip, RiderPrefix + "batch2", 185000, "VND");
        await _fixture.SeedIntentAsync(secondTrip, ReleaseKind,
            ReservationKey(secondReservation), DriverPrefix + "batch2");
        var batchAuthority = new ScriptedDriverAuthority(
            new DriverReleaseVerdict.Released(), new DriverReleaseVerdict.Released());
        var executor = _fixture.NewExecutor(driverAuthority: batchAuthority, claimBatchSize: 1);

        var firstCycle = await executor.RunOnceAsync(CancellationToken.None);
        var secondCycle = await executor.RunOnceAsync(CancellationToken.None);

        Assert.Equal(new TripCleanupDrainSummary(1, 1, 0, 0), firstCycle);
        Assert.Equal(new TripCleanupDrainSummary(1, 1, 0, 0), secondCycle);
        Assert.Equal(2, batchAuthority.ReleasedCommits);
    }

    [Fact]
    public async Task Restart_convergence_is_database_truth_not_memory()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        await _fixture.SeedCancelledTripRowAsync(tripId, RiderPrefix + "restart", 185000, "VND");
        await _fixture.SeedIntentAsync(tripId, ReleaseKind, ReservationKey(reservationId),
            DriverPrefix + "restart");
        var authority = new ScriptedDriverAuthority(new DriverReleaseVerdict.Released());
        var firstWorker = _fixture.NewExecutor(driverAuthority: authority);
        _ = await firstWorker.RunOnceAsync(CancellationToken.None);

        // A fresh executor (fresh provider, fresh worker id) deterministically
        // trusts only the durable rows: nothing is claimed twice, the
        // terminal verdict is read from the database.
        var restartedWorker = _fixture.NewExecutor(driverAuthority: authority);
        var summary = await restartedWorker.RunOnceAsync(CancellationToken.None);

        Assert.Equal(0, summary.Claimed);
        var row = await LoadAsync(tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.Completed, row.ExecutorState);
        Assert.Equal(1, row.AttemptCount);
    }

    [Fact]
    public async Task Locked_candidate_is_skipped_without_waiting_for_other_worker()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        await _fixture.SeedCancelledTripRowAsync(tripId, RiderPrefix + "locked", 1, "VND");
        await _fixture.SeedIntentAsync(tripId, ReleaseKind, ReservationKey(reservationId), DriverPrefix + "locked");
        await using var connection = await _fixture.DataSource.OpenConnectionAsync();
        await using var transaction = await connection.BeginTransactionAsync();
        await using var command = connection.CreateCommand();
        command.CommandText = "SELECT 1 FROM trip_cleanup_intents FOR UPDATE";
        await command.ExecuteNonQueryAsync();
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(5));
        var authority = new ScriptedDriverAuthority(new DriverReleaseVerdict.Released());
        var result = await _fixture.NewExecutor(driverAuthority: authority).RunOnceAsync(deadline.Token);
        Assert.Equal(0, result.Claimed);
        Assert.Empty(authority.Calls);
        await transaction.RollbackAsync();
    }

    [Fact]
    public async Task Reclaimed_lease_prevents_late_worker_from_overwriting_new_verdict()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        await _fixture.SeedCancelledTripRowAsync(tripId, RiderPrefix + "fenced", 1, "VND");
        await _fixture.SeedIntentAsync(tripId, ReleaseKind, ReservationKey(reservationId), DriverPrefix + "fenced");
        var blocked = new BlockingReleaseAuthority();
        var oldRun = _fixture.NewExecutor(driverAuthority: blocked).RunOnceAsync(CancellationToken.None);
        await blocked.Entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
        await using var connection = await _fixture.DataSource.OpenConnectionAsync();
        await using var expire = connection.CreateCommand();
        expire.CommandText = "UPDATE trip_cleanup_intents SET \"ClaimExpiresUtc\" = now() - interval '1 second'";
        await expire.ExecuteNonQueryAsync();
        var current = _fixture.NewExecutor(driverAuthority: new ScriptedDriverAuthority(
            new DriverReleaseVerdict.StaleReservationConflict("newer reservation")));
        try
        {
            Assert.Equal(1, (await current.RunOnceAsync(CancellationToken.None)).PermanentFailures);
        }
        finally
        {
            blocked.Resume.TrySetResult(new DriverReleaseVerdict.Released());
        }
        Assert.Equal(0, (await oldRun).Completed);
        var row = await LoadAsync(tripId, ReleaseKind, reservationId);
        Assert.Equal((int)TripCleanupExecutionState.PermanentFailure, row.ExecutorState);
        Assert.Contains("newer reservation", row.LastError);
        Assert.Equal(2, row.AttemptCount);
        Assert.Null(row.CompletedUtc);
    }

    private sealed class BlockingReleaseAuthority : IDriverReleaseAuthority
    {
        public TaskCompletionSource<bool> Entered { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public TaskCompletionSource<DriverReleaseVerdict> Resume { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public Task<DriverReleaseVerdict> ReleaseAsync(DriverReleaseInvocation invocation, CancellationToken cancellationToken)
        {
            Entered.TrySetResult(true);
            return Resume.Task.WaitAsync(cancellationToken);
        }
    }

    [Fact]
    public async Task Database_failure_leaves_obligation_intact_and_next_poll_can_complete()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        await _fixture.SeedCancelledTripRowAsync(tripId, RiderPrefix + "dbfault", 1, "VND");
        await _fixture.SeedIntentAsync(tripId, ReleaseKind, ReservationKey(reservationId), DriverPrefix + "dbfault");
        var authority = new ScriptedDriverAuthority(new DriverReleaseVerdict.Released());
        var worker = _fixture.NewExecutor(driverAuthority: authority);
        await using var connection = await _fixture.DataSource.OpenConnectionAsync();
        await using var command = connection.CreateCommand();
        command.CommandText = "ALTER TABLE trip_cleanup_intents RENAME TO temporarily_unavailable_cleanup";
        await command.ExecuteNonQueryAsync();
        try
        {
            await Assert.ThrowsAsync<Npgsql.PostgresException>(() => worker.RunOnceAsync(CancellationToken.None));
            Assert.Empty(authority.Calls);
        }
        finally
        {
            command.CommandText = "ALTER TABLE temporarily_unavailable_cleanup RENAME TO trip_cleanup_intents";
            await command.ExecuteNonQueryAsync();
        }
        Assert.Equal(0, (await LoadAsync(tripId, ReleaseKind, reservationId)).AttemptCount);
        Assert.Equal(1, (await worker.RunOnceAsync(CancellationToken.None)).Completed);
    }

    [Fact]
    public async Task Retry_delay_is_durable_and_prevents_immediate_redispatch()
    {
        var tripId = Guid.NewGuid();
        var reservationId = Guid.NewGuid();
        await _fixture.SeedCancelledTripRowAsync(tripId, RiderPrefix + "delay", 1, "VND");
        await _fixture.SeedIntentAsync(tripId, ReleaseKind, ReservationKey(reservationId), DriverPrefix + "delay");
        var authority = new ScriptedDriverAuthority(new DriverReleaseVerdict.Unknown("unconfirmed"));
        var worker = _fixture.NewExecutor(driverAuthority: authority, retryDelaySeconds: 300);
        await worker.RunOnceAsync(CancellationToken.None);
        var row = await LoadAsync(tripId, ReleaseKind, reservationId);
        Assert.NotNull(row.ClaimExpiresUtc);
        Assert.Null(row.ClaimedBy);
        Assert.Null(row.CompletedUtc);
        var restarted = _fixture.NewExecutor(driverAuthority: authority);
        Assert.Equal(0, (await restarted.RunOnceAsync(CancellationToken.None)).Claimed);
        Assert.Single(authority.Calls);
    }

    private static string ReservationKey(Guid reservationId) => reservationId.ToString("D");

    private async Task<TripCleanupRow> LoadAsync(Guid tripId, string kind, Guid reservationId) =>
        (await _fixture.LoadIntentAsync(tripId, kind, ReservationKey(reservationId)))
        ?? throw new InvalidOperationException($"Intent row for {tripId}/{kind} vanished.");

    private async Task<TripCleanupRow> LoadRowAsync(Guid tripId, string kind, string identity) =>
        (await _fixture.LoadIntentAsync(tripId, kind, identity))
        ?? throw new InvalidOperationException($"Intent row for {tripId}/{kind} vanished.");
}
