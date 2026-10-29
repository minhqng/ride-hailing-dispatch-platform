using Microsoft.EntityFrameworkCore;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Application;

// A-owned wire contract for the W11 replacement precheck. Property names are
// serialized with the web defaults used by both hosts; Matching posts exactly
// its ReplacementRoundRequest shape and expects the same request echoed back.
public sealed record TripReplacementAttempt(Guid TripId, int MatchingRound, int Ordinal,
    string DriverId, Guid ReservationId, int ObservedDriverVersion);
public sealed record TripReplacementRequest(TripReplacementAttempt SupersededAttempt,
    int NewMatchingRound, Guid SourceOperationId, long TripAuthorityVersion);
public sealed record TripReplacementCleanup(TripReplacementAttempt Identity, DateTime ReleasedAt);
public sealed record TripReplacementPermission(TripReplacementRequest Request, TripReplacementCleanup Cleanup);
public sealed record TripReplacementDecision(bool Permitted, TripReplacementPermission? Permission,
    string? Reason, bool Retryable = false);

public sealed record DriverReplacementEvidence(string Kind, string? DriverId, Guid? TripId,
    Guid? ReservationId, DateTimeOffset? ReleasedAt, string? Reason);

public interface IDriverReplacementEvidence
{
    Task<DriverReplacementEvidence> QueryAsync(TripReplacementAttempt identity, CancellationToken ct);
}

/// <summary>
/// Read-only Driver reservation evidence adapter. Trip never mutates Driver
/// reservations here; it asks Driver for the exact historical release of the
/// superseded (D,T,R) identity and otherwise denies.
/// </summary>
public sealed class HttpDriverReplacementEvidence(IHttpClientFactory clients, IConfiguration config)
    : IDriverReplacementEvidence
{
    public bool Configured =>
        !string.IsNullOrWhiteSpace(config["DriverReplacementEvidence:BaseUrl"]) &&
        !string.IsNullOrWhiteSpace(config["DriverReplacementEvidence:BearerToken"]);

    public async Task<DriverReplacementEvidence> QueryAsync(TripReplacementAttempt identity, CancellationToken ct)
    {
        if (!Configured) return new("Unavailable", null, null, null, null, "driver-evidence-not-configured");
        // Bound this hop so a hung Driver surfaces as a retryable Trip answer
        // instead of being aborted only by Matching's outer budget.
        using var budget = CancellationTokenSource.CreateLinkedTokenSource(ct);
        budget.CancelAfter(TimeSpan.FromSeconds(3));
        try
        {
            using var response = await clients.CreateClient("DriverReplacementEvidence").GetAsync(
                $"/internal/driver/reservations/{identity.ReservationId:D}" +
                $"?driverId={Uri.EscapeDataString(identity.DriverId)}&tripId={identity.TripId:D}", budget.Token);
            if (!response.IsSuccessStatusCode)
                return new("Unavailable", null, null, null, null, $"driver-evidence-http-{(int)response.StatusCode}");
            var reply = await response.Content.ReadFromJsonAsync<DriverReservationEvidenceReply>(
                new System.Text.Json.JsonSerializerOptions(System.Text.Json.JsonSerializerDefaults.Web), budget.Token);
            return reply is null
                ? new("Unavailable", null, null, null, null, "driver-evidence-empty")
                : new(reply.Kind, reply.DriverId, reply.TripId, reply.ReservationId, reply.ReleasedAt, reply.Reason);
        }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested)
        { return new("Unavailable", null, null, null, null, "driver-evidence-timeout"); }
        catch (HttpRequestException)
        { return new("Unavailable", null, null, null, null, "driver-evidence-transport"); }
        catch (System.Text.Json.JsonException)
        { return new("Unavailable", null, null, null, null, "driver-evidence-malformed"); }
        catch (NotSupportedException)
        { return new("Unavailable", null, null, null, null, "driver-evidence-malformed"); }
    }

    private sealed record DriverReservationEvidenceReply(string Kind, string? DriverId = null,
        Guid? TripId = null, Guid? ReservationId = null, DateTimeOffset? ReleasedAt = null, string? Reason = null);
}

/// <summary>
/// Production Trip authority for Matching's replacement precheck. The durable
/// admission and the outbox command are written atomically with the rescue
/// conclusion; this service only re-reads that admission, re-reads the live
/// Trip window, and obtains Driver's exact released_at. It is deliberately not
/// a distributed lock: Matching's local round admission and Trip's OCC remain
/// the assignment fence, so a stale permission cannot create a second
/// authoritative replacement assignment.
/// </summary>
public sealed class TripReplacementAuthorityService(DbContextOptions<TripDbContext> options,
    IDriverReplacementEvidence driver)
{
    public async Task<TripReplacementDecision> CheckAsync(TripReplacementRequest request, CancellationToken ct)
    {
        var old = request.SupersededAttempt;
        if (request.NewMatchingRound < 1 || old is null || old.TripId == Guid.Empty ||
            old.MatchingRound < 0 || old.Ordinal < 0 || old.ObservedDriverVersion < 0 ||
            string.IsNullOrWhiteSpace(old.DriverId) || old.DriverId.Length > 128 ||
            old.ReservationId == Guid.Empty || request.SourceOperationId == Guid.Empty ||
            request.TripAuthorityVersion < 1)
            return Denied("invalid-replacement-request");

        await using var db = new TripDbContext(options);
        var admission = await db.ReplacementAdmissions.AsNoTracking()
            .SingleOrDefaultAsync(x => x.TripId == old.TripId, ct);
        if (admission is null) return Denied("replacement-not-admitted");
        if (admission.RevokedAt is not null) return Denied("replacement-revoked");
        if (admission.SupersededMatchingRound != old.MatchingRound ||
            admission.NewMatchingRound != request.NewMatchingRound ||
            !string.Equals(admission.DriverId, old.DriverId, StringComparison.Ordinal) ||
            admission.ReservationId != old.ReservationId ||
            admission.SourceOperationId != request.SourceOperationId ||
            admission.TripVersion != request.TripAuthorityVersion)
            return Denied("replacement-lineage-mismatch");

        var row = await db.Trips.AsNoTracking().SingleOrDefaultAsync(x => x.TripId == old.TripId, ct);
        if (row is null) return Denied("trip-not-found");
        var trip = TripMapper.ToDomain(row);
        if (trip.State != TripState.Matching || trip.MatchingRound != admission.NewMatchingRound ||
            trip.AssignedDriverId is not null || trip.ReservationId is not null)
            return Denied("trip-not-awaiting-replacement");

        var release = await db.CleanupIntents.AsNoTracking().SingleOrDefaultAsync(x =>
            x.TripId == old.TripId && x.Kind == "ReleaseReservation" &&
            x.Identity == old.ReservationId.ToString("D") &&
            x.DriverId == old.DriverId && x.MatchingRound == old.MatchingRound, ct);
        if (release?.ConfirmedAt is null) return Denied("release-not-confirmed");

        var evidence = await driver.QueryAsync(old, ct);
        switch (evidence.Kind)
        {
            case "Unavailable":
            case "DependencyUnavailable":
                return new(false, null, evidence.Reason ?? "driver-release-unavailable", Retryable: true);
            case "HistoricallyReleased":
                break;
            case "CurrentlyOwned":
            case "CurrentlyOwnedByOther":
            case "NotObserved":
            case "HistoricallyCompleted":
            case "ContradictoryIdentity":
            case "ValidationFailure":
            case "DefinitivelyRejected":
                return Denied(evidence.Reason ?? "driver-release-not-exact");
            // An unknown/renamed kind is contract drift, not evidence of a
            // denial; retry so a rolling deployment can recover.
            default:
                return new(false, null, "driver-evidence-unknown-shape", Retryable: true);
        }

        if (!string.Equals(evidence.DriverId, old.DriverId, StringComparison.Ordinal) ||
            evidence.TripId != old.TripId || evidence.ReservationId != old.ReservationId)
            return Denied(evidence.Reason ?? "driver-release-not-exact");
        // Coherent but incomplete evidence is a contract violation, never a
        // conclusive denial.
        if (evidence.ReleasedAt is not { } releasedAt || releasedAt == default)
            return new(false, null, "driver-evidence-missing-release", Retryable: true);

        // Driver's timestamptz is exact to the instant; normalize any explicit
        // offset to UTC instead of relabeling an ambiguous local value.
        return new(true, new(request, new(old, releasedAt.UtcDateTime)), null);
    }

    private static TripReplacementDecision Denied(string reason) => new(false, null, reason);
}
