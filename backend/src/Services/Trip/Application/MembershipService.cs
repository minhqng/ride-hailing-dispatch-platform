using Microsoft.EntityFrameworkCore;
using Trip.Domain.Membership;
using Trip.Infrastructure.Persistence;

namespace Trip.Application;

public sealed record MembershipSnapshot(
    string RiderId,
    MembershipBenefit Benefit,
    MembershipStats Stats,
    string? NextTier,
    MembershipProgress? Progress,
    bool IsOverride,
    DateTime UpdatedAt);

// Reads Trip-owned completed+paid stats, resolves the effective tier, and
// persists the single membership row idempotently. The rolling window uses
// completed_at (fallback updated_at), excludes CANCELLED/FAILED rows, and
// counts a completed trip as paid only when a non-CASH method was
// payment-authorized, or a CASH trip has a durable driver cash-collection
// attestation. The simulator authorization on a CASH trip is the frozen start
// prerequisite, not money truth, so it never counts as paid spend. There is no
// refund model in this slice; a future refund marker must be excluded here.
public sealed class MembershipService(TripDbContext db, MembershipOptions options)
{
    public async Task<MembershipSnapshot> GetAsync(
        string riderId, DateTime nowUtc, CancellationToken cancellationToken = default)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(riderId);
        options.Validate();
        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        var overrideTier = options.OverrideFor(riderId);
        var isOverride = overrideTier is not null;

        var stats = await LoadStatsAsync(riderId, now, cancellationToken).ConfigureAwait(false);
        var evaluation = MembershipPolicy.Evaluate(
            stats, options.Thresholds(), options.RequireBothThresholds, overrideTier);
        var benefit = options.BenefitFor(evaluation.Tier);
        var updatedAt = await PersistAsync(
            riderId, evaluation.Tier, isOverride, now, cancellationToken).ConfigureAwait(false);

        return new MembershipSnapshot(
            riderId, benefit, stats, evaluation.Progress?.NextTier,
            evaluation.Progress, isOverride, updatedAt);
    }

    // Called from quote/create. A missing database keeps the legacy quote
    // preview working as BRONZE; a configured database failure propagates.
    public async Task<MembershipBenefit> GetBenefitAsync(
        string riderId, DateTime nowUtc, CancellationToken cancellationToken = default)
    {
        if (options.OverrideFor(riderId) is { } overrideTier)
            return options.BenefitFor(overrideTier);
        if (!HasDatabase()) return options.BenefitFor(MembershipTier.Bronze);
        var snapshot = await GetAsync(riderId, nowUtc, cancellationToken).ConfigureAwait(false);
        return snapshot.Benefit;
    }

    // Idempotent completion hook: recomputes from the just-committed Trip row.
    // Repeating it produces the same tier and no duplicate row.
    public async Task ApplyCompletionAsync(
        string riderId, DateTime nowUtc, CancellationToken cancellationToken = default)
    {
        if (!HasDatabase()) return;
        await GetAsync(riderId, nowUtc, cancellationToken).ConfigureAwait(false);
    }

    private async Task<MembershipStats> LoadStatsAsync(
        string riderId, DateTime now, CancellationToken ct)
    {
        var from = now.AddDays(-options.WindowDays);
        if (!HasDatabase())
            return new MembershipStats(0, 0, from, now, options.WindowDays);

        // Starting a cash trip requires simulator authorization. Paid spend
        // for cash requires the current driver's durable attestation.
        var cashPaidTrips = db.CurrentCashCollections().Select(x => x.TripId);
        var spend = await db.Trips.AsNoTracking()
            .Where(x => x.RiderId == riderId &&
                x.State == "COMPLETED" &&
                (x.CompletedAt ?? x.UpdatedAt) >= from &&
                (x.CompletedAt ?? x.UpdatedAt) <= now &&
                x.FareAmountMinor != null && x.FareAmountMinor > 0 &&
                (x.PaymentMethod == "CASH" ? cashPaidTrips.Contains(x.TripId) : x.IsPaymentAuthorized))
            .Select(x => x.FareAmountMinor ?? 0)
            .ToListAsync(ct).ConfigureAwait(false);

        return new MembershipStats(spend.Count, spend.Sum(), from, now, options.WindowDays);
    }

    private async Task<DateTime> PersistAsync(
        string riderId, string tier, bool isOverride, DateTime now, CancellationToken ct)
    {
        if (!HasDatabase()) return now;

        RiderMembership? row = null;
        try
        {
            row = await db.Memberships
                .SingleOrDefaultAsync(x => x.RiderId == riderId, ct)
                .ConfigureAwait(false);
            if (row is null)
            {
                row = RiderMembership.Create(riderId, tier, isOverride, now);
                db.Memberships.Add(row);
                await db.SaveChangesAsync(ct).ConfigureAwait(false);
                return row.UpdatedAt;
            }

            if (!string.Equals(row.Tier, tier, StringComparison.Ordinal) ||
                row.IsOverride != isOverride)
            {
                row.Apply(tier, isOverride, now);
                await db.SaveChangesAsync(ct).ConfigureAwait(false);
            }

            return row.UpdatedAt;
        }
        catch (DbUpdateException)
        {
            // Concurrent first reads race on the primary key. Detach only the
            // losing row (never clear unrelated Trip changes), then re-read the
            // committed winner; repeating the calculation is idempotent.
            if (row is not null) db.Entry(row).State = EntityState.Detached;
            var winner = await db.Memberships.AsNoTracking()
                .SingleOrDefaultAsync(x => x.RiderId == riderId, ct)
                .ConfigureAwait(false);
            return winner?.UpdatedAt ?? now;
        }
    }

    private bool HasDatabase()
    {
        try
        {
            return db.Database.ProviderName is not null;
        }
        catch (InvalidOperationException)
        {
            return false;
        }
    }
}
