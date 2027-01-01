using Matching.Infrastructure.Persistence;
using DriverMatchingRelay;
using RideHailing.Messaging;

namespace Matching.Messaging;

/// <summary>One in-flight publication per instance; database locks end before transport.</summary>
public sealed class MatchingOutboxRelay
{
    private readonly MatchingOutboxStore store;
    private readonly IIsolatedRelayPublisher publisher;
    private readonly IsolatedRelayOptions options;
    private readonly HashSet<string> approved;
    private readonly SemaphoreSlim gate = new(1);
    private readonly string workerId = "matching-" + Guid.NewGuid().ToString("N");
    private readonly TimeProvider clock;
    private Guid? cursor;
    private DateTimeOffset retryAfter;
    public string Status { get; private set; } = "idle";
    public int LastExcluded { get; private set; }

    public MatchingOutboxRelay(MatchingOutboxStore store, IIsolatedRelayPublisher publisher,
        IsolatedRelayOptions options, string environment, TimeProvider? clock = null)
    {
        options.Validate(environment, MatchingRelayEligibility.OwnedEvents);
        this.store = store; this.publisher = publisher; this.options = options;
        this.clock = clock ?? TimeProvider.System;
        approved = new(options.ApprovedEvents, StringComparer.Ordinal);
    }

    public async Task<bool> RunOnceAsync(CancellationToken ct = default)
    {
        if (!options.Enabled) return false;
        await gate.WaitAsync(ct);
        try
        {
            if (DateTimeOffset.UtcNow < retryAfter) return false;
            var page = await store.ClaimEligibleAsync(workerId, options.ScanLimit, cursor, approved, ct);
            cursor = page.Cursor;
            LastExcluded = page.Excluded;
            var row = page.Claim;
            if (row is null)
            {
                if (page.Excluded > 0) Status = "contract-excluded";
                else if (Status is "Confirmed" or "idle") Status = "idle";
                return false;
            }
            if (row.LeaseExpiresAt <= clock.GetUtcNow().UtcDateTime.AddSeconds(options.PublishSeconds + options.SettlementSeconds))
            { Status = "lease-too-short"; return true; }
            var envelope = MatchingRelayEligibility.Read(row, approved)!;
            using var deadline = CancellationTokenSource.CreateLinkedTokenSource(ct);
            deadline.CancelAfter(TimeSpan.FromSeconds(options.PublishSeconds));
            var outcome = await publisher.PublishAsync(envelope, deadline.Token);
            Status = outcome.ToString();
            if (outcome != PublishOutcome.Confirmed)
                retryAfter = DateTimeOffset.UtcNow.AddSeconds(options.RetrySeconds);
            // Unknown and shutdown deliberately retain the lease: the broker may already have it.
            if (outcome == PublishOutcome.Unknown || ct.IsCancellationRequested) return true;
            using var settle = CancellationTokenSource.CreateLinkedTokenSource(ct);
            settle.CancelAfter(TimeSpan.FromSeconds(options.SettlementSeconds));
            if (!await store.SettleAsync(row.MessageId, workerId, row.LeaseToken!.Value, outcome,
                    outcome == PublishOutcome.Confirmed ? null : "broker-" + outcome, settle.Token))
                Status = "lease-lost";
            return true;
        }
        finally { gate.Release(); }
    }
}
