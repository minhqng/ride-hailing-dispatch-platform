using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using RideHailing.Messaging;

namespace Trip.Application;

/// <summary>
/// Read-only current location of the Trip's assigned Driver, as returned by
/// Driver's service authority. It is a nullable result: absence is represented
/// by null, never by a default coordinate.
/// </summary>
public sealed record DriverLocationSnapshot(
    string DriverId,
    double Latitude,
    double Longitude,
    DateTime CapturedAt,
    double? AccuracyMeters,
    string Status);

/// <summary>
/// Optional Rider-visible Driver profile as returned by Driver's authority.
/// Personal and vehicle fields are nullable; absence is never filled in.
/// </summary>
public sealed record DriverProfileSnapshot(
    string DriverId,
    string? DisplayName,
    string? VehicleModel,
    string? VehicleColor,
    string? VehiclePlate,
    string Status);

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

    /// <summary>
    /// Current authoritative location for one Driver. Missing configuration,
    /// an unknown Driver and an absent location all return null; a malformed
    /// or mismatched authority body throws so no caller can render invented
    /// coordinates.
    /// </summary>
    public async Task<DriverLocationSnapshot?> GetLocationAsync(string driverId, CancellationToken ct)
    {
        if (!Configured) return null;
        using var response = await clients.CreateClient("DriverAuthority").GetAsync(
            "internal/driver/" + Uri.EscapeDataString(driverId) + "/location", ct);
        if (response.StatusCode == HttpStatusCode.NotFound) return null;
        response.EnsureSuccessStatusCode();
        var result = await response.Content.ReadFromJsonAsync<DriverLocationSnapshot>(ct);
        if (result is null ||
            !string.Equals(result.DriverId, driverId, StringComparison.Ordinal) ||
            !double.IsFinite(result.Latitude) || !double.IsFinite(result.Longitude) ||
            result.CapturedAt == default || string.IsNullOrWhiteSpace(result.Status))
            throw new JsonException("Invalid driver location authority response.");
        return result;
    }

    /// <summary>
    /// Optional Rider-visible profile for one Driver. Missing configuration,
    /// an unknown Driver and a Driver without a profile all return null; a
    /// malformed or mismatched authority body throws so no caller can render
    /// invented personal data.
    /// </summary>
    public async Task<DriverProfileSnapshot?> GetProfileAsync(string driverId, CancellationToken ct)
    {
        if (!Configured) return null;
        using var response = await clients.CreateClient("DriverAuthority").GetAsync(
            "internal/driver/" + Uri.EscapeDataString(driverId) + "/profile", ct);
        if (response.StatusCode == HttpStatusCode.NotFound) return null;
        response.EnsureSuccessStatusCode();
        var result = await response.Content.ReadFromJsonAsync<DriverProfileSnapshot>(ct);
        if (result is null ||
            !string.Equals(result.DriverId, driverId, StringComparison.Ordinal) ||
            string.IsNullOrWhiteSpace(result.Status))
            throw new JsonException("Invalid driver profile authority response.");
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
