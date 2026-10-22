using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Metadata.Builders;
using RideHailing.Messaging;

namespace Matching.Infrastructure.Persistence;

/// <summary>Local storage only. No worker, network publisher, or production activation.</summary>
public sealed class MatchingOutboxStore
{
    private readonly DbContextOptions<MatchingDbContext> _options;
    private readonly TimeProvider _clock;
    private readonly OutboxDeliveryOptions _policy;

    public MatchingOutboxStore(DbContextOptions<MatchingDbContext> options, TimeProvider clock,
        OutboxDeliveryOptions policy)
    {
        ArgumentNullException.ThrowIfNull(options);
        ArgumentNullException.ThrowIfNull(clock);
        ArgumentNullException.ThrowIfNull(policy);
        policy.Validate();
        _options = options;
        _clock = clock;
        _policy = policy;
    }

    internal static void ConfigureDelivery(EntityTypeBuilder<MatchingOutboxRecord> e)
    {
        e.Property(x => x.DeliveryState).HasMaxLength(16).HasDefaultValue("PENDING");
        e.Property(x => x.AttemptCount).HasDefaultValue(0);
        e.Property(x => x.WorkerId).HasMaxLength(128);
        e.Property(x => x.LastOutcome).HasMaxLength(32);
        e.Property(x => x.LastErrorCode).HasMaxLength(128);
        e.HasIndex(x => new { x.DeliveryState, x.NextAttemptAt, x.LeaseExpiresAt });
        e.ToTable(t =>
        {
            t.HasCheckConstraint("CK_matching_outbox_state", "\"DeliveryState\" IN ('PENDING','RETRY_WAIT','LEASED','SENT','PARKED') AND \"AttemptCount\" >= 0");
            t.HasCheckConstraint("CK_matching_outbox_lease", "(\"DeliveryState\" = 'LEASED' AND \"WorkerId\" IS NOT NULL AND \"LeaseToken\" IS NOT NULL AND \"LeaseExpiresAt\" IS NOT NULL) OR (\"DeliveryState\" <> 'LEASED' AND \"WorkerId\" IS NULL AND \"LeaseToken\" IS NULL AND \"LeaseExpiresAt\" IS NULL)");
            t.HasCheckConstraint("CK_matching_outbox_confirmed", "(\"DeliveryState\" = 'SENT') = (\"ConfirmedAt\" IS NOT NULL)");
            t.HasCheckConstraint("CK_matching_outbox_retry", "\"DeliveryState\" <> 'RETRY_WAIT' OR \"NextAttemptAt\" IS NOT NULL");
        });
    }

    public async Task<IReadOnlyList<MatchingOutboxRecord>> ClaimAsync(string workerId, int limit,
        CancellationToken ct = default)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(workerId);
        if (workerId.Length > 128)
        {
            throw new ArgumentOutOfRangeException(nameof(workerId));
        }

        if (limit is < 1 or > 100)
        {
            throw new ArgumentOutOfRangeException(nameof(limit));
        }

        var now = _clock.GetUtcNow().UtcDateTime;
        await using var db = new MatchingDbContext(_options);
        await using var tx = await db.Database.BeginTransactionAsync(ct);
        // Exhausted crash leases are included in the locked batch and parked. No
        // network call runs under these locks; returned envelopes are stored originals.
        var rows = await db.Set<MatchingOutboxRecord>().FromSqlInterpolated($"""
            SELECT * FROM matching_outbox
            WHERE ("DeliveryState" IN ('PENDING','RETRY_WAIT') AND
                   ("NextAttemptAt" IS NULL OR "NextAttemptAt" <= {now}))
               OR ("DeliveryState" = 'LEASED' AND "LeaseExpiresAt" <= {now})
            ORDER BY "MessageId" LIMIT {limit} FOR UPDATE SKIP LOCKED
            """).ToListAsync(ct);
        var claimed = new List<MatchingOutboxRecord>();
        foreach (var row in rows)
        {
            if (row.AttemptCount >= _policy.MaxAttempts)
            {
                row.DeliveryState = "PARKED";
                row.WorkerId = null;
                row.LeaseToken = null;
                row.LeaseExpiresAt = null;
                row.NextAttemptAt = null;
                row.LastOutcome = "BudgetExhausted";
                row.LastErrorCode = "attempt-budget-exhausted";
                continue;
            }

            row.DeliveryState = "LEASED";
            row.AttemptCount++;
            row.WorkerId = workerId;
            row.LeaseToken = Guid.NewGuid();
            row.LeaseExpiresAt = now + _policy.LeaseDuration;
            row.NextAttemptAt = null;
            claimed.Add(row);
        }
        await db.SaveChangesAsync(ct);
        await tx.CommitAsync(ct);
        return claimed;
    }

    /// <summary>Only a positive simulated/future broker confirmation can set SENT.</summary>
    public async Task<bool> SettleAsync(Guid messageId, string workerId, Guid leaseToken,
        PublishOutcome outcome, string? errorCode = null, CancellationToken ct = default)
    {
        if (!Enum.IsDefined(outcome))
        {
            throw new ArgumentOutOfRangeException(nameof(outcome));
        }

        ArgumentException.ThrowIfNullOrWhiteSpace(workerId);
        var now = _clock.GetUtcNow().UtcDateTime;
        await using var db = new MatchingDbContext(_options);
        var confirmed = outcome == PublishOutcome.Confirmed;
        // One SQL CAS is essential: expiry/reclaim may occur between a read and write.
        var affected = await db.Database.ExecuteSqlInterpolatedAsync($"""
            UPDATE matching_outbox
            SET "DeliveryState" = CASE WHEN {confirmed} THEN 'SENT'
                    WHEN "AttemptCount" >= {_policy.MaxAttempts} THEN 'PARKED' ELSE 'RETRY_WAIT' END,
                "ConfirmedAt" = { (confirmed ? (DateTime?)now : null) },
                "NextAttemptAt" = CASE WHEN {confirmed} OR "AttemptCount" >= {_policy.MaxAttempts}
                    THEN NULL ELSE {now + _policy.RetryDelay} END,
                "WorkerId" = NULL, "LeaseToken" = NULL, "LeaseExpiresAt" = NULL,
                "LastOutcome" = {outcome.ToString()}, "LastErrorCode" = {Bound(errorCode)}
            WHERE "MessageId" = {messageId} AND "DeliveryState" = 'LEASED'
                AND "WorkerId" = {workerId} AND "LeaseToken" = {leaseToken} AND "LeaseExpiresAt" > {now}
            """, ct);
        return affected == 1;
    }

    private static string? Bound(string? value) => value is null ? null : value[..Math.Min(128, value.Length)];
}

public sealed record OutboxDeliveryOptions(int MaxAttempts, TimeSpan LeaseDuration, TimeSpan RetryDelay)
{
    public void Validate()
    {
        if (MaxAttempts is < 1 or > 100 || LeaseDuration < TimeSpan.FromSeconds(1) ||
            LeaseDuration > TimeSpan.FromHours(1) || RetryDelay < TimeSpan.FromSeconds(1) ||
            RetryDelay > TimeSpan.FromDays(1))
        {
            throw new ArgumentOutOfRangeException(nameof(OutboxDeliveryOptions), "Invalid bounded delivery policy.");
        }
    }
}
