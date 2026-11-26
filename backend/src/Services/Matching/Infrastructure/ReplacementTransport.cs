using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Matching.Application;

namespace Matching.Infrastructure;

/// <summary>
/// Authenticated Trip authority adapter for the W11 replacement precheck.
/// Denial is explicit; transport/dependency failures are Unavailable so the
/// consumer retries instead of permanently rejecting the command.
/// </summary>
public sealed class HttpTripReplacementAuthority(IHttpClientFactory clients) : ITripReplacementAuthority
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    public async Task<ReplacementAuthorityCheck> CheckAsync(ReplacementRoundRequest request, CancellationToken ct)
    {
        using var response = await clients.CreateClient("TripReplacementAuthority")
            .PostAsJsonAsync("/internal/trip/replacement-authority/check", request, Json, ct);
        if (response.StatusCode == HttpStatusCode.BadRequest)
            return ReplacementAuthorityCheck.Denied;
        if (!response.IsSuccessStatusCode)
            return ReplacementAuthorityCheck.Unavailable;
        try
        {
            var reply = await response.Content.ReadFromJsonAsync<TripReplacementAuthorityReply>(Json, ct);
            if (reply?.Permitted is not { } permitted)
                return ReplacementAuthorityCheck.Unavailable;
            if (!permitted) return ReplacementAuthorityCheck.Denied;
            // A success status that claims permission must echo this exact
            // request with complete cleanup evidence; anything else is a
            // contract/transport anomaly, not a business denial, so it retries
            // instead of dead-lettering.
            return reply.Permission is { Cleanup: not null } permission &&
                permission.Request == request
                ? ReplacementAuthorityCheck.Grant(permission)
                : ReplacementAuthorityCheck.Unavailable;
        }
        catch (JsonException)
        {
            return ReplacementAuthorityCheck.Unavailable;
        }
    }

    private sealed record TripReplacementAuthorityReply(bool? Permitted,
        ReplacementRoundPermission? Permission, string? Reason);
}

/// <summary>
/// Authenticated Driver authority transport. Query returns exact historical
/// release evidence; Reserve is the guarded service-to-service mutation added
/// for ordinary matching. Driver remains the only writer of reservation state.
/// </summary>
public sealed class HttpDriverReservationAuthority(IHttpClientFactory clients,
    MatchingAuthorityHealth? health = null,
    DriverAuthorityCircuitBreaker? breaker = null) : IDriverReservationAuthority
{
    private void Complete(DriverAuthorityCircuitBreaker.Admission? admission, bool healthy, bool canceled)
    {
        if (canceled) { admission?.Dispose(); return; }
        if (healthy)
        {
            health?.MarkDriverReachable();
            admission?.Success();
        }
        else
        {
            health?.MarkDriverUnreachable("driver-authority-invalid-or-unavailable");
            admission?.Failure();
        }
    }

    private static string FastFailReason(string gate) => "degraded:driver-authority-" + gate;

    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    public Task<ReservationQueryReply> QueryAsync(ClaimedAttempt identity, CancellationToken ct) =>
        QueryAsync(identity, ct, ct);

    public async Task<ReservationQueryReply> QueryAsync(ClaimedAttempt identity, CancellationToken ct, CancellationToken caller)
    {
        DriverAuthorityCircuitBreaker.Admission? admission = null;
        if (breaker is not null && !breaker.TryEnter(out admission, out var queryGate))
            return new ReservationQueryReply.DependencyUnavailable(FastFailReason(queryGate));
        var healthy = false;
        var canceled = false;
        try
        {
            using var response = await clients.CreateClient("DriverReservationAuthority").GetAsync(
                $"/internal/driver/reservations/{identity.ReservationId:D}" +
                $"?driverId={Uri.EscapeDataString(identity.DriverId)}&tripId={identity.TripId:D}", ct);
            if (response.StatusCode == HttpStatusCode.BadRequest)
                { healthy = true; return new ReservationQueryReply.ValidationFailure("driver-evidence-validation-failure"); }
            if (!response.IsSuccessStatusCode)
                return new ReservationQueryReply.DependencyUnavailable(
                    $"degraded:driver-evidence-http-{(int)response.StatusCode}");
            var reply = await response.Content.ReadFromJsonAsync<DriverEvidenceReply>(Json, ct);
            if (reply is null) return new ReservationQueryReply.DependencyUnavailable("degraded:driver-evidence-empty");
            ReservationQueryReply result = reply.Kind switch
            {
                "DefinitivelyRejected" when !string.IsNullOrWhiteSpace(reply.DriverId) && reply.DriverId is { } d && reply.TripId is { } t && t != Guid.Empty && reply.ReservationId != Guid.Empty && reply.Version is >= 0 && !string.IsNullOrWhiteSpace(reply.Reason) =>
                    new ReservationQueryReply.DefinitivelyRejected(d, t, reply.ReservationId, reply.Version!.Value,
                        reply.Reason ?? "rejected"),
                "CurrentlyOwned" when !string.IsNullOrWhiteSpace(reply.DriverId) && reply.DriverId is { } d && reply.TripId is { } t && t != Guid.Empty && reply.ReservationId != Guid.Empty && reply.Version is >= 0 =>
                    new ReservationQueryReply.CurrentlyOwned(d, t, reply.ReservationId, reply.Version!.Value),
                "HistoricallyReleased" when !string.IsNullOrWhiteSpace(reply.DriverId) && reply.DriverId is { } d && reply.TripId is { } t &&
                    reply.ReleasedAt is { } releasedAt && releasedAt != default && reply.ReservationId != Guid.Empty && t != Guid.Empty =>
                    new ReservationQueryReply.HistoricallyReleased(d, t, reply.ReservationId, releasedAt.UtcDateTime),
                "HistoricallyCompleted" when !string.IsNullOrWhiteSpace(reply.DriverId) && reply.DriverId is { } d && reply.TripId is { } t &&
                    reply.CompletedAt is { } completedAt && completedAt != default && reply.ReservationId != Guid.Empty && t != Guid.Empty =>
                    new ReservationQueryReply.HistoricallyCompleted(d, t, reply.ReservationId, completedAt.UtcDateTime),
                "CurrentlyOwnedByOther" when !string.IsNullOrWhiteSpace(reply.DriverId) && reply.DriverId is { } d &&
                    reply.Status is "RESERVED" or "ON_TRIP" && reply.CurrentReservationId is { } r && r != Guid.Empty &&
                    reply.CurrentTripId is { } currentTrip && currentTrip != Guid.Empty =>
                    new ReservationQueryReply.CurrentlyOwnedByOther(d, reply.Status ?? "UNKNOWN",
                        reply.CurrentReservationId, reply.CurrentTripId),
                "NotObserved" when !string.IsNullOrWhiteSpace(reply.DriverId) && reply.DriverId is { } d && reply.TripId is { } t && t != Guid.Empty && reply.ReservationId != Guid.Empty =>
                    new ReservationQueryReply.NotObserved(d, t, reply.ReservationId),
                "ContradictoryIdentity" when !string.IsNullOrWhiteSpace(reply.Reason) => new ReservationQueryReply.ContradictoryIdentity(
                    reply.Reason ?? "contradictory-identity"),
                "ValidationFailure" when !string.IsNullOrWhiteSpace(reply.Reason) => new ReservationQueryReply.ValidationFailure(
                    reply.Reason ?? "validation-failure"),
                "DependencyUnavailable" => new ReservationQueryReply.DependencyUnavailable(
                    reply.Reason ?? "degraded:driver-db-unavailable"),
                _ => new ReservationQueryReply.DependencyUnavailable("degraded:driver-evidence-unknown-shape"),
            };
            healthy = result is not ReservationQueryReply.DependencyUnavailable;
            return result;
        }
        catch (OperationCanceledException) when (caller.IsCancellationRequested)
        { canceled = true; throw; }
        catch (OperationCanceledException) when (!caller.IsCancellationRequested)
        { return new ReservationQueryReply.DependencyUnavailable("degraded:driver-evidence-timeout"); }
        catch (HttpRequestException)
        { return new ReservationQueryReply.DependencyUnavailable("degraded:driver-evidence-transport"); }
        catch (JsonException)
        { return new ReservationQueryReply.DependencyUnavailable("degraded:driver-evidence-malformed"); }
        catch (NotSupportedException)
        { return new ReservationQueryReply.DependencyUnavailable("degraded:driver-evidence-malformed"); }
        finally { Complete(admission, healthy, canceled); }
    }

    public Task<ReservationReserveReply> ReserveAsync(ClaimedAttempt identity, CancellationToken ct) =>
        ReserveAsync(identity, ct, ct);

    public async Task<ReservationReserveReply> ReserveAsync(ClaimedAttempt identity, CancellationToken ct, CancellationToken caller)
    {
        DriverAuthorityCircuitBreaker.Admission? admission = null;
        if (breaker is not null && !breaker.TryEnter(out admission, out var reserveGate))
            return new ReservationReserveReply.DependencyUnavailable(FastFailReason(reserveGate));
        var healthy = false;
        var canceled = false;
        try
        {
            // The reservation attempt is the logical operation identity. The
            // Driver outbox records this exact causal lineage; retries reuse it.
            var command = new RideHailing.Messaging.DriverRuntimeCommand(identity.ReservationId,
                identity.TripId, identity.DriverId, identity.ReservationId, identity.MatchingRound,
                identity.ObservedDriverVersion, identity.TripId.ToString("D"));
            using var response = await clients.CreateClient("DriverReservationAuthority")
                .PostAsJsonAsync("/internal/driver/reservations/reserve", command, Json, ct);
            if (response.StatusCode == HttpStatusCode.BadRequest)
                { healthy = true; return new ReservationReserveReply.ValidationFailure("driver-reserve-validation-failure"); }
            if (response.StatusCode == HttpStatusCode.NotFound)
                { healthy = true; return new ReservationReserveReply.NotFound(); }
            if (!response.IsSuccessStatusCode)
                return new ReservationReserveReply.DependencyUnavailable(
                    $"degraded:driver-reserve-http-{(int)response.StatusCode}");
            var reply = await response.Content.ReadFromJsonAsync<DriverReserveReply>(Json, ct);
            if (reply is null) return new ReservationReserveReply.DependencyUnavailable("degraded:driver-reserve-empty");

            static bool Exact(ClaimedAttempt id, DriverReserveReply r) =>
                string.Equals(id.DriverId, r.DriverId, StringComparison.Ordinal) &&
                id.TripId == r.TripId && id.ReservationId == r.ReservationId;

            ReservationReserveReply result = reply.Outcome switch
            {
                "Reserved" or "ReplaySuccess" when Exact(identity, reply) && reply.Version > identity.ObservedDriverVersion =>
                    reply.Outcome == "Reserved"
                        ? new ReservationReserveReply.Reserved(identity.DriverId, identity.TripId, identity.ReservationId, reply.Version!.Value)
                        : new ReservationReserveReply.ReplaySuccess(identity.DriverId, identity.TripId, identity.ReservationId, reply.Version!.Value),
                "DefinitivelyRejected" when Exact(identity, reply) &&
                    reply.ExpectedVersion == identity.ObservedDriverVersion && !string.IsNullOrWhiteSpace(reply.Reason) =>
                    new ReservationReserveReply.DefinitivelyRejected(identity.DriverId, identity.TripId,
                        identity.ReservationId, identity.ObservedDriverVersion, reply.Reason!),
                "DifferentReservationConflict" when !string.IsNullOrWhiteSpace(reply.Reason) =>
                    new ReservationReserveReply.DifferentReservationConflict(reply.Reason!),
                "VersionConflict" when reply.Version is >= 0 =>
                    new ReservationReserveReply.VersionConflict(reply.Version.Value),
                "NotAvailable" when !string.IsNullOrWhiteSpace(reply.Reason) =>
                    new ReservationReserveReply.NotAvailable(reply.Reason!),
                "NotFound" => new ReservationReserveReply.NotFound(),
                "ValidationFailure" when !string.IsNullOrWhiteSpace(reply.Reason) =>
                    new ReservationReserveReply.ValidationFailure(reply.Reason!),
                "DependencyUnavailable" => new ReservationReserveReply.DependencyUnavailable(
                    reply.Reason ?? "degraded:driver-reserve-unavailable"),
                // A success-shaped reply that cannot prove this exact attempt
                // is contract drift, not reservation evidence.
                "Reserved" or "ReplaySuccess" or "DefinitivelyRejected" when
                    !string.IsNullOrWhiteSpace(reply.DriverId) && reply.TripId is not null && reply.ReservationId is not null =>
                    new ReservationReserveReply.ContradictoryIdentity("driver-reserve-reply-binding-mismatch"),
                _ => new ReservationReserveReply.DependencyUnavailable("degraded:driver-reserve-invalid-protocol")
            };
            healthy = result is not (ReservationReserveReply.DependencyUnavailable or ReservationReserveReply.ContradictoryIdentity);
            return result;
        }
        catch (OperationCanceledException) when (caller.IsCancellationRequested)
        { canceled = true; throw; }
        catch (OperationCanceledException) when (!caller.IsCancellationRequested)
        { return new ReservationReserveReply.DependencyUnavailable("degraded:driver-reserve-timeout"); }
        catch (HttpRequestException)
        { return new ReservationReserveReply.DependencyUnavailable("degraded:driver-reserve-transport"); }
        catch (JsonException)
        { return new ReservationReserveReply.DependencyUnavailable("degraded:driver-reserve-malformed"); }
        catch (NotSupportedException)
        { return new ReservationReserveReply.DependencyUnavailable("degraded:driver-reserve-malformed"); }
        finally { Complete(admission, healthy, canceled); }
    }

    private sealed record DriverEvidenceReply(string Kind, string? DriverId, Guid? TripId,
        Guid ReservationId, int? Version = null, DateTimeOffset? ReleasedAt = null,
        DateTimeOffset? CompletedAt = null, string? Status = null,
        Guid? CurrentReservationId = null, Guid? CurrentTripId = null, string? Reason = null);

    private sealed record DriverReserveReply(string Outcome, string? DriverId = null, Guid? TripId = null,
        Guid? ReservationId = null, int? ExpectedVersion = null, int? Version = null, string? Reason = null);
}
