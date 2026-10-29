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
public sealed class HttpCandidateStartGate(IHttpClientFactory clients) : ICandidateStartGate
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
            if (response.StatusCode == HttpStatusCode.BadRequest)
                return CandidateStartVerdict.NotPermitted;
            if (!response.IsSuccessStatusCode)
                return CandidateStartVerdict.Unknown;
            var reply = await response.Content.ReadFromJsonAsync<TripCandidateStartReply>(Json, ct);
            return reply?.Permitted switch
            {
                true => CandidateStartVerdict.Permitted,
                false => CandidateStartVerdict.NotPermitted,
                null => CandidateStartVerdict.Unknown
            };
        }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested)
        { return CandidateStartVerdict.Unknown; }
        catch (HttpRequestException) { return CandidateStartVerdict.Unknown; }
        catch (JsonException) { return CandidateStartVerdict.Unknown; }
        catch (NotSupportedException) { return CandidateStartVerdict.Unknown; }
    }

    private sealed record TripCandidateStartReply(bool? Permitted, string? Reason, bool? Retryable);
}
