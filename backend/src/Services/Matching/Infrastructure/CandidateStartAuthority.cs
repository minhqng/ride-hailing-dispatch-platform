using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Matching.Application;

namespace Matching.Infrastructure;

/// <summary>
/// Authenticated Trip permission observation for one exact matching round.
/// A denial is conclusive only when Trip returns a valid 200 denial; every
/// transport/contract anomaly is Unknown so the caller fails closed and
/// retries instead of treating an outage as cancellation evidence.
/// </summary>
public sealed class HttpCandidateStartGate(IHttpClientFactory clients,
    MatchingAuthorityHealth? health = null) : ICandidateStartGate
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    public async Task<CandidateStartVerdict> CheckAsync(Guid tripId, int matchingRound, CancellationToken ct)
    {
        if (tripId == Guid.Empty || matchingRound < 0) return CandidateStartVerdict.NotPermitted;
        try
        {
            using var response = await clients.CreateClient("CandidateStartAuthority")
                .PostAsJsonAsync("/internal/trip/candidate-start/check",
                    new { tripId, matchingRound }, Json, ct);
            if (response.StatusCode is HttpStatusCode.OK or HttpStatusCode.BadRequest)
                health?.MarkTripReachable();
            else
                health?.MarkTripUnreachable($"trip-authority-http-{(int)response.StatusCode}");
            if (response.StatusCode == HttpStatusCode.BadRequest)
                return CandidateStartVerdict.NotPermitted;
            if (!response.IsSuccessStatusCode)
                return CandidateStartVerdict.Unknown;
            var reply = await response.Content.ReadFromJsonAsync<TripCandidateStartReply>(Json, ct);
            // A permission must echo this exact round; an unbound success is
            // contract drift, not a permit for the caller's attempt.
            if (reply?.Permitted is not { } permitted || reply.TripId != tripId ||
                reply.MatchingRound != matchingRound)
                return CandidateStartVerdict.Unknown;
            return permitted ? CandidateStartVerdict.Permitted : CandidateStartVerdict.NotPermitted;
        }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested)
        { health?.MarkTripUnreachable("trip-authority-timeout"); return CandidateStartVerdict.Unknown; }
        catch (HttpRequestException)
        { health?.MarkTripUnreachable("trip-authority-transport"); return CandidateStartVerdict.Unknown; }
        catch (JsonException)
        { health?.MarkTripUnreachable("trip-authority-malformed"); return CandidateStartVerdict.Unknown; }
        catch (NotSupportedException)
        { health?.MarkTripUnreachable("trip-authority-malformed"); return CandidateStartVerdict.Unknown; }
    }

    private sealed record TripCandidateStartReply(bool? Permitted, string? Reason, bool? Retryable,
        Guid TripId, int MatchingRound);
}
