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
/// Authenticated Driver readback for exact historical release evidence. Only
/// query is implemented: the production reservation-mutation transport remains
/// explicitly unapproved and fail-closed.
/// </summary>
public sealed class HttpDriverReservationAuthority(IHttpClientFactory clients) : IDriverReservationAuthority
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    public async Task<ReservationQueryReply> QueryAsync(ClaimedAttempt identity, CancellationToken ct)
    {
        try
        {
            using var response = await clients.CreateClient("DriverReservationAuthority").GetAsync(
                $"/internal/driver/reservations/{identity.ReservationId:D}" +
                $"?driverId={Uri.EscapeDataString(identity.DriverId)}&tripId={identity.TripId:D}", ct);
            if (response.StatusCode == HttpStatusCode.BadRequest)
                return new ReservationQueryReply.ValidationFailure("driver-evidence-validation-failure");
            if (!response.IsSuccessStatusCode)
                return new ReservationQueryReply.DependencyUnavailable(
                    $"degraded:driver-evidence-http-{(int)response.StatusCode}");
            var reply = await response.Content.ReadFromJsonAsync<DriverEvidenceReply>(Json, ct);
            if (reply is null) return new ReservationQueryReply.DependencyUnavailable("degraded:driver-evidence-empty");
            return reply.Kind switch
            {
                "DefinitivelyRejected" when reply.DriverId is { } d && reply.TripId is { } t =>
                    new ReservationQueryReply.DefinitivelyRejected(d, t, reply.ReservationId, reply.Version ?? 0,
                        reply.Reason ?? "rejected"),
                "CurrentlyOwned" when reply.DriverId is { } d && reply.TripId is { } t =>
                    new ReservationQueryReply.CurrentlyOwned(d, t, reply.ReservationId, reply.Version ?? 0),
                "HistoricallyReleased" when reply.DriverId is { } d && reply.TripId is { } t &&
                    reply.ReleasedAt is { } releasedAt =>
                    new ReservationQueryReply.HistoricallyReleased(d, t, reply.ReservationId, releasedAt.UtcDateTime),
                "HistoricallyCompleted" when reply.DriverId is { } d && reply.TripId is { } t &&
                    reply.CompletedAt is { } completedAt =>
                    new ReservationQueryReply.HistoricallyCompleted(d, t, reply.ReservationId, completedAt.UtcDateTime),
                "CurrentlyOwnedByOther" when reply.DriverId is { } d =>
                    new ReservationQueryReply.CurrentlyOwnedByOther(d, reply.Status ?? "UNKNOWN",
                        reply.CurrentReservationId, reply.CurrentTripId),
                "NotObserved" when reply.DriverId is { } d && reply.TripId is { } t =>
                    new ReservationQueryReply.NotObserved(d, t, reply.ReservationId),
                "ContradictoryIdentity" => new ReservationQueryReply.ContradictoryIdentity(
                    reply.Reason ?? "contradictory-identity"),
                "ValidationFailure" => new ReservationQueryReply.ValidationFailure(
                    reply.Reason ?? "validation-failure"),
                "DependencyUnavailable" => new ReservationQueryReply.DependencyUnavailable(
                    reply.Reason ?? "degraded:driver-db-unavailable"),
                _ => new ReservationQueryReply.DependencyUnavailable("degraded:driver-evidence-unknown-shape"),
            };
        }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested)
        { return new ReservationQueryReply.DependencyUnavailable("degraded:driver-evidence-timeout"); }
        catch (HttpRequestException)
        { return new ReservationQueryReply.DependencyUnavailable("degraded:driver-evidence-transport"); }
        catch (JsonException)
        { return new ReservationQueryReply.DependencyUnavailable("degraded:driver-evidence-malformed"); }
        catch (NotSupportedException)
        { return new ReservationQueryReply.DependencyUnavailable("degraded:driver-evidence-malformed"); }
    }

    public Task<ReservationReserveReply> ReserveAsync(ClaimedAttempt identity, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        return Task.FromResult<ReservationReserveReply>(new ReservationReserveReply.DependencyUnavailable(
            "degraded:reservation-transport-not-approved"));
    }

    private sealed record DriverEvidenceReply(string Kind, string? DriverId, Guid? TripId,
        Guid ReservationId, int? Version = null, DateTimeOffset? ReleasedAt = null,
        DateTimeOffset? CompletedAt = null, string? Status = null,
        Guid? CurrentReservationId = null, Guid? CurrentTripId = null, string? Reason = null);
}
