using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using RideHailing.Messaging;

namespace Trip.Application;

public sealed class DriverAuthorityClient(IHttpClientFactory clients, IConfiguration config)
{
    public bool Configured => !string.IsNullOrWhiteSpace(config["DriverAuthority:BaseUrl"]) &&
        !string.IsNullOrWhiteSpace(config["DriverAuthority:BearerToken"]);

    public async Task<DriverAssignmentState?> AssignmentAsync(string driverId, CancellationToken ct)
    {
        if (!Configured) throw new HttpRequestException("Driver authority not configured.");
        using var response = await clients.CreateClient("DriverAuthority").GetAsync(
            "internal/driver/" + Uri.EscapeDataString(driverId) + "/assignment", ct);
        if (response.StatusCode == HttpStatusCode.NotFound) return null;
        response.EnsureSuccessStatusCode();
        var result = await response.Content.ReadFromJsonAsync<DriverAssignmentState>(ct);
        if (result?.DriverId != driverId || result.Version < 0) throw new JsonException("Invalid authority identity.");
        return result;
    }

    public async Task<DriverRuntimeResult> ExecuteAsync(string kind, DriverRuntimeCommand command, CancellationToken ct)
    {
        if (!Configured) return new("DependencyUnavailable");
        var route = kind switch { "Start" => "internal/driver/trips/start", "Complete" => "internal/driver/trips/complete", "Release" => "internal/driver/reservations/release",
            _ => throw new ArgumentOutOfRangeException(nameof(kind)) };
        try
        {
            using var response = await clients.CreateClient("DriverAuthority").PostAsJsonAsync(route, command, ct);
            if (response.StatusCode is HttpStatusCode.OK or HttpStatusCode.Conflict or HttpStatusCode.PreconditionFailed or HttpStatusCode.BadRequest or HttpStatusCode.NotFound)
            {
                var result = await response.Content.ReadFromJsonAsync<DriverRuntimeResult>(ct);
                if (response.IsSuccessStatusCode && result?.Outcome is "Applied" or "Replay" && result.Version is >= 0)
                    return result;
                if (response.StatusCode is HttpStatusCode.Conflict or HttpStatusCode.PreconditionFailed && result?.Outcome is "Conflict" or "PreconditionFailed")
                    return new("Conflict");
            }
            return new("UnknownOutcome");
        }
        catch (Exception ex) when (!ct.IsCancellationRequested && ex is HttpRequestException or TaskCanceledException or JsonException)
        { return new("UnknownOutcome"); }
    }
}
