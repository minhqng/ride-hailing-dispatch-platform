using System.Net.Http.Json;
using RideHailing.Messaging;

namespace Driver.Application;

public sealed class HttpTripLifecycleAuthority(IHttpClientFactory clients, IConfiguration config) : ITripLifecycleAuthority
{
    public async Task<TripLifecycleEvidence> CheckAsync(DriverTripOperation operation, DriverTripLifecycleRequest command, CancellationToken ct)
    {
        if (string.IsNullOrWhiteSpace(config["TripAuthority:BaseUrl"]) || string.IsNullOrWhiteSpace(config["TripAuthority:BearerToken"]))
            return new(TripLifecyclePermission.Unknown, operation, command);
        try
        {
            var wire = new DriverRuntimeCommand(command.OperationId, command.TripId, command.DriverId,
                command.ReservationId, command.MatchingRound, command.ExpectedVersion, command.Lineage?.CorrelationId ?? "");
            using var response = await clients.CreateClient("TripAuthority").PostAsJsonAsync("internal/trip/driver-authority",
                new DriverTripAuthorityQuery(operation.ToString(), wire), ct);
            if (!response.IsSuccessStatusCode) return new(TripLifecyclePermission.Unknown, operation, command);
            var evidence = await response.Content.ReadFromJsonAsync<DriverTripAuthorityResult>(ct);
            return new(evidence?.Granted == true ? TripLifecyclePermission.Granted : TripLifecyclePermission.Denied, operation, command);
        }
        catch (Exception ex) when (ex is HttpRequestException or System.Text.Json.JsonException or OperationCanceledException && !ct.IsCancellationRequested)
        { throw new TripLifecycleAuthorityUnavailableException("Trip authority unavailable.", ex); }
    }
}
