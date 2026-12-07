using System.Text.Json;
using Trip.Domain;

namespace Trip.Infrastructure.Persistence;

// jsonb representation of the ordered intermediate stops. Legacy rows have a
// NULL column and rehydrate as an empty list. The persisted shape is a plain
// array of latitude/longitude objects so any SQL/client can inspect it:
//   [{"latitude":10.8,"longitude":106.7}]
internal static class RideStopsJson
{
    private static readonly JsonSerializerOptions Options = new(JsonSerializerDefaults.Web);

    private sealed record StopDto(double Latitude, double Longitude);

    public static string? Serialize(IReadOnlyList<GeoPoint>? stops)
    {
        if (stops is null || stops.Count == 0)
        {
            return null;
        }

        var payload = stops.Select(stop => new StopDto(stop.Latitude, stop.Longitude)).ToArray();
        return JsonSerializer.Serialize(payload, Options);
    }

    public static IReadOnlyList<GeoPoint> Deserialize(string? json)
    {
        if (string.IsNullOrWhiteSpace(json))
        {
            return Array.Empty<GeoPoint>();
        }

        try
        {
            var payload = JsonSerializer.Deserialize<List<StopDto>>(json, Options);
            if (payload is null || payload.Count == 0)
            {
                return Array.Empty<GeoPoint>();
            }

            return Array.AsReadOnly(payload
                .Select(stop => new GeoPoint(stop.Latitude, stop.Longitude))
                .ToArray());
        }
        catch (Exception ex) when (ex is JsonException or NotSupportedException or ArgumentException)
        {
            throw new ArgumentException("Persisted ride stops are corrupted.", nameof(json), ex);
        }
    }
}
