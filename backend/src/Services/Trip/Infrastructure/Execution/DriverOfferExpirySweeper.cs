using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Microsoft.Extensions.Options;
using RideHailing.Messaging;
using Trip.Application;
using Trip.Infrastructure.Persistence;

namespace Trip.Infrastructure.Execution;

/// <summary>
/// Bounded, additive sweeper for abandoned current offers. It never invents
/// expiry: a candidate is due only while Driver's authoritative assignment is
/// exactly RESERVED for the Trip row and Driver's immutable <c>reservedAt</c>
/// plus the shared <c>DriverOffer:TtlSeconds</c> has passed. The resulting
/// path is the same as an explicit EXPIRED reject: durable ReleaseReservation
/// obligation, exact guarded Driver release, then Trip's pre-acceptance
/// release/rematch (or rescue cancellation). Failures leave the offer in place
/// for the next poll; nothing is silently evicted.
/// </summary>
public sealed class DriverOfferExpirySweeper : BackgroundService
{
    private readonly IServiceScopeFactory _scopes;
    private readonly DriverOfferPolicy _policy;
    private readonly DriverOfferSweeperOptions _options;
    private readonly ILogger<DriverOfferExpirySweeper> _logger;

    public DriverOfferExpirySweeper(
        IServiceScopeFactory scopes,
        DriverOfferPolicy policy,
        IOptions<DriverOfferSweeperOptions> options,
        ILogger<DriverOfferExpirySweeper> logger)
    {
        _scopes = scopes;
        _policy = policy;
        _options = options.Value;
        _options.Validate();
        _logger = logger;
    }

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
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
                    _logger.LogError(ex, "Driver offer expiry sweep failed; the next poll retries the same exact offers.");
                }
                if (!await timer.WaitForNextTickAsync(stoppingToken)) break;
            }
        }
        catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
        {
            // Normal shutdown.
        }
    }

    /// <summary>One bounded sweep; public so operators/tests can pump a cycle.</summary>
    public async Task<DriverOfferSweepSummary> RunOnceAsync(CancellationToken ct)
    {
        var candidates = await ReadCandidatesAsync(ct);
        var due = 0;
        var expired = 0;
        var alreadyResolved = 0;
        var stale = 0;
        var unknown = 0;

        foreach (var candidate in candidates)
        {
            ct.ThrowIfCancellationRequested();
            try
            {
                using var scope = _scopes.CreateScope();
                var db = scope.ServiceProvider.GetRequiredService<TripDbContext>();
                var options = scope.ServiceProvider.GetRequiredService<DbContextOptions<TripDbContext>>();
                var authority = scope.ServiceProvider.GetRequiredService<IDriverOfferAuthority>();

                DriverAssignmentState? assignment;
                try
                {
                    assignment = await authority.AssignmentAsync(candidate.DriverId, ct);
                }
                catch (Exception ex) when (!ct.IsCancellationRequested)
                {
                    _logger.LogWarning(ex,
                        "Offer expiry skipped {TripId}: Driver assignment could not be read; no local expiry is invented.",
                        candidate.TripId);
                    continue;
                }

                var now = DateTime.UtcNow;
                if (!DriverOfferSweep.IsDue(assignment, candidate.TripId, candidate.DriverId,
                        candidate.ReservationId, candidate.MatchingRound, _policy, now))
                {
                    if (assignment is { Status: "RESERVED", ReservedAt: null } &&
                        assignment.TripId == candidate.TripId &&
                        assignment.ReservationId == candidate.ReservationId)
                        _logger.LogWarning(
                            "Offer expiry skipped {TripId}: Driver RESERVED assignment has no authoritative reservedAt.",
                            candidate.TripId);
                    continue;
                }

                due++;
                var result = await DriverOfferConclusion.ExecuteAsync(db, options, authority,
                    candidate.TripId, candidate.DriverId, candidate.ReservationId,
                    candidate.MatchingRound, assignment!.Version, expired: true, now, ct);
                switch (result.Outcome)
                {
                    case DriverOfferExecutionOutcome.Expired:
                        expired++;
                        _logger.LogInformation(
                            "Expired abandoned offer {TripId}/{ReservationId} at round {Round}; release and rematch concluded.",
                            candidate.TripId, candidate.ReservationId, candidate.MatchingRound);
                        break;
                    case DriverOfferExecutionOutcome.AlreadyResolved:
                        alreadyResolved++;
                        break;
                    case DriverOfferExecutionOutcome.UnknownOutcome:
                        unknown++;
                        _logger.LogWarning(
                            "Offer expiry outcome unknown for {TripId}/{ReservationId}; durable obligation remains for reconciliation.",
                            candidate.TripId, candidate.ReservationId);
                        break;
                    default:
                        stale++;
                        _logger.LogInformation(
                            "Offer expiry skipped {TripId}/{ReservationId}: {Outcome}.",
                            candidate.TripId, candidate.ReservationId, result.Outcome);
                        break;
                }
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                throw;
            }
            catch (Exception ex)
            {
                _logger.LogError(ex,
                    "Offer expiry failed for {TripId}/{ReservationId}; the exact offer is retried next poll.",
                    candidate.TripId, candidate.ReservationId);
            }
        }

        return new(candidates.Count, due, expired, alreadyResolved, stale, unknown);
    }

    private async Task<List<DriverOfferSweepCandidate>> ReadCandidatesAsync(CancellationToken ct)
    {
        using var scope = _scopes.CreateScope();
        var db = scope.ServiceProvider.GetRequiredService<TripDbContext>();
        return await db.Trips.AsNoTracking()
            .Where(x => x.State == "DRIVER_RESERVED" &&
                x.AssignedDriverId != null && x.ReservationId != null)
            .OrderBy(x => x.UpdatedAt)
            .Take(_options.BatchSize)
            .Select(x => new DriverOfferSweepCandidate(
                x.TripId, x.AssignedDriverId!, x.ReservationId!.Value, x.MatchingRound))
            .ToListAsync(ct);
    }
}

public sealed record DriverOfferSweepCandidate(
    Guid TripId, string DriverId, Guid ReservationId, int MatchingRound);

public sealed record DriverOfferSweepSummary(
    int Scanned, int Due, int Expired, int AlreadyResolved, int Stale, int Unknown);

public sealed class DriverOfferSweeperOptions
{
    /// <summary>Bounded poll cadence for due offers.</summary>
    public int PollIntervalSeconds { get; set; } = 5;

    /// <summary>Bounded candidates per sweep; keeps one poll O(batch), not O(trips).</summary>
    public int BatchSize { get; set; } = 20;

    public void Validate()
    {
        ArgumentOutOfRangeException.ThrowIfLessThan(PollIntervalSeconds, 1);
        ArgumentOutOfRangeException.ThrowIfGreaterThan(PollIntervalSeconds, 3600);
        ArgumentOutOfRangeException.ThrowIfLessThan(BatchSize, 1);
        ArgumentOutOfRangeException.ThrowIfGreaterThan(BatchSize, 1000);
    }
}
