using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Matching.Domain;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Npgsql;
using RideHailing.Messaging;

namespace Matching.Application;

public sealed record RideRequested(Guid TripId, int MatchingRound, double PickupLatitude, double PickupLongitude);
public enum IntakeKind { Accepted, Replay, Conflict, Invalid, AcceptanceUnknown }
public sealed record IntakeOutcome(IntakeKind Kind, string Reason)
{
    // A transport may ACK only after the local transaction is confirmed durable.
    public bool AckEligible => Kind is IntakeKind.Accepted or IntakeKind.Replay;
}

/// <summary>Matching-owned intake core; deliberately has no broker or public route.</summary>
public sealed class RideRequestedIntakeService(
    DbContextOptions<MatchingDbContext> options, ProgressiveMatchingPolicy policy, TimeProvider clock)
{
    public async Task<IntakeOutcome> AcceptAsync(MessageEnvelopeV1<RideRequested> message, CancellationToken ct = default)
    {
        try
        {
            message.Validate();
            var p = message.Payload;
            if (message.MessageType != "RideRequested" || p.TripId == Guid.Empty || p.MatchingRound < 0 ||
                !Guid.TryParse(message.AggregateId, out var aggregate) || aggregate != p.TripId ||
                message.AggregateVersion is null || message.CorrelationId.Length > 256 ||
                string.IsNullOrWhiteSpace(message.CausationId) || message.CausationId.Length > 256 ||
                !double.IsFinite(p.PickupLatitude) || !double.IsFinite(p.PickupLongitude) ||
                p.PickupLatitude is < -90 or > 90 || p.PickupLongitude is < -180 or > 180)
                return new(IntakeKind.Invalid, "invalid-authoritative-input");
        }
        catch (ArgumentException) { return new(IntakeKind.Invalid, "invalid-envelope"); }
        policy.ThrowIfInvalid();
        try
        {
            // Only logical identity/receipt races converge. Other constraints stay loud.
            try { return await AcceptCoreAsync(message, ct); }
            catch (DbUpdateException ex) when (ex.InnerException is PostgresException
                { SqlState: PostgresErrorCodes.UniqueViolation, ConstraintName:
                    MatchingDbContext.RoundPkName or "PK_matching_inputs" or "PK_matching_receipts" })
            { return await AcceptCoreAsync(message, ct); }
        }
        catch (Exception ex) when (MatchingRoundService.IsCallerCanceledQuery(ex, ct))
        {
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (Exception ex) when (MatchingRoundService.IsConnectionFailure(ex, ct))
        {
            return new(IntakeKind.AcceptanceUnknown, "commit-not-confirmed:replay-same-message");
        }
    }

    private async Task<IntakeOutcome> AcceptCoreAsync(MessageEnvelopeV1<RideRequested> message, CancellationToken ct)
    {
        var payload = message.Payload;
        // Normalize signed zero so equivalent coordinates have one business identity.
        var facts = payload with { PickupLatitude = payload.PickupLatitude == 0 ? 0 : payload.PickupLatitude,
            PickupLongitude = payload.PickupLongitude == 0 ? 0 : payload.PickupLongitude };
        var business = Fingerprint(new { Facts = facts, SourceVersion = message.AggregateVersion });
        var envelope = Fingerprint(message);
        await using var db = new MatchingDbContext(options);
        await using var tx = await db.Database.BeginTransactionAsync(ct);
        var now = clock.GetUtcNow().UtcDateTime;
        // Claim the transport identity first. The deferred same-service FK is
        // checked at COMMIT, after its authoritative input has been persisted.
        // Nothing is ACK eligible while this uncommitted claim is visible only
        // to this transaction. Concurrent duplicate inserts wait on PostgreSQL.
        var claimed = await db.Database.ExecuteSqlInterpolatedAsync($"""
            INSERT INTO matching_receipts ("MessageId", "TripId", "MatchingRound", "MessageFingerprint", "Result", "AcceptedAt")
            VALUES ({message.MessageId}, {payload.TripId}, {payload.MatchingRound}, {envelope}, 'ACCEPTED', {now})
            ON CONFLICT ("MessageId") DO NOTHING
            """, ct);
        if (claimed == 0)
        {
            var receipt = await db.MatchingReceipts.AsNoTracking().SingleAsync(x => x.MessageId == message.MessageId, ct);
            return new(receipt.MessageFingerprint == envelope ? IntakeKind.Replay : IntakeKind.Conflict, "message-receipt");
        }
        var input = await db.MatchingInputs.AsNoTracking().SingleOrDefaultAsync(x =>
            x.TripId == payload.TripId && x.MatchingRound == payload.MatchingRound, ct);
        if (input is not null && input.BusinessFingerprint != business)
            return new(IntakeKind.Conflict, "logical-input-fingerprint-mismatch");
        if (input is null)
        {
            // Never convert a legacy round with incomplete lineage into progressive work.
            if (await db.MatchingRounds.AnyAsync(x => x.TripId == payload.TripId && x.MatchingRound == payload.MatchingRound && !x.Progressive, ct))
                return new(IntakeKind.Conflict, "legacy-round-has-no-authoritative-input");
            var initial = policy.S0;
            var round = MatchingRoundRecord.Create(payload.TripId, payload.MatchingRound, initial.RankingConfigVersion,
                now, initial.RadiusMeters, initial.CandidateBudget, initial.FreshnessThreshold.TotalSeconds,
                initial.RequiredCapability, "{}", now);
            round.EnableProgressive();
            db.MatchingRounds.Add(round);
            db.MatchingInputs.Add(new MatchingInputRecord
            {
                TripId = payload.TripId, MatchingRound = payload.MatchingRound,
                PickupLatitude = facts.PickupLatitude, PickupLongitude = facts.PickupLongitude,
                SourceVersion = message.AggregateVersion!.Value, MessageId = message.MessageId,
                CorrelationId = message.CorrelationId, CausationId = message.CausationId!,
                BusinessFingerprint = business, PolicyJson = JsonSerializer.Serialize(policy), AcceptedAt = now
            });
        }
        await db.SaveChangesAsync(ct);
        await tx.CommitAsync(ct);
        return new(input is null ? IntakeKind.Accepted : IntakeKind.Replay, "durably-accepted");
    }

    private static string Fingerprint<T>(T value) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(JsonSerializer.Serialize(value))));
}
