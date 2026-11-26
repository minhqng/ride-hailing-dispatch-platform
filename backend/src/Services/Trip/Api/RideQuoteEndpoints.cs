using System.Text.Json;
using Trip.Application;

namespace Trip.Api;

// POST /quotes: authenticated Rider, read-only fare preview. It accepts the
// same pickup/dropoff JSON shape as POST /rides but never creates a Trip and
// never touches the Trip database. The returned quote is advisory: CreateRide
// remains the authority, re-validates the points, re-prices and freezes its
// own FareSnapshot. quoteId is opaque, unpersisted and not accepted by
// CreateRide.
//
// The body is parsed explicitly (rather than model-bound) so missing fields,
// malformed JSON and non-finite/overflowing numbers all return the stable
// error envelope instead of a framework-generated 400.
public static class RideQuoteEndpoints
{
    public static void MapRideQuoteEndpoints(this WebApplication app)
    {
        app.MapPost("/quotes", HandleQuoteAsync).RequireAuthorization("Rider");
    }

    public sealed record RideQuoteDto(
        Guid QuoteId,
        FareDto Fare,
        double DistanceKm,
        int EtaMinutes,
        DateTime ExpiresAt,
        string QuoteVersion)
    {
        public static RideQuoteDto FromDomain(RideQuote quote) => new(
            quote.QuoteId,
            new FareDto(
                quote.Fare.AmountMinor,
                quote.Fare.Currency,
                quote.Fare.PriceVersion,
                quote.Fare.FrozenAt),
            quote.DistanceKm,
            quote.EtaMinutes,
            quote.ExpiresAt,
            quote.QuoteVersion);
    }

    private static async Task<IResult> HandleQuoteAsync(HttpContext http, CancellationToken ct)
    {
        JsonDocument document;
        try
        {
            document = await JsonDocument.ParseAsync(http.Request.Body, cancellationToken: ct)
                .ConfigureAwait(false);
        }
        catch (JsonException)
        {
            return BadRequest(http, ErrorCodes.ValidationFailed,
                "The request body must be valid JSON.");
        }

        using (document)
        {
            var root = document.RootElement;
            if (root.ValueKind != JsonValueKind.Object ||
                !root.TryGetProperty("pickup", out var pickup) ||
                !root.TryGetProperty("dropoff", out var dropoff) ||
                pickup.ValueKind != JsonValueKind.Object ||
                dropoff.ValueKind != JsonValueKind.Object)
            {
                return BadRequest(http, ErrorCodes.ValidationFailed,
                    "Pickup and dropoff are required.");
            }

            if (!TryReadCoordinate(pickup, "latitude", out var pickupLatitude, out var coordinateError) ||
                !TryReadCoordinate(pickup, "longitude", out var pickupLongitude, out coordinateError) ||
                !TryReadCoordinate(dropoff, "latitude", out var dropoffLatitude, out coordinateError) ||
                !TryReadCoordinate(dropoff, "longitude", out var dropoffLongitude, out coordinateError))
            {
                return BadRequest(http, ErrorCodes.ValidationFailed,
                    coordinateError ?? "The request is invalid.");
            }

            if (!RideQuotePolicy.TryCreate(
                    pickupLatitude, pickupLongitude,
                    dropoffLatitude, dropoffLongitude,
                    DateTime.UtcNow,
                    out var quote,
                    out var validationError))
            {
                return BadRequest(http, ErrorCodes.ValidationFailed,
                    validationError ?? "The request is invalid.");
            }

            return Results.Ok(RideQuoteDto.FromDomain(quote));
        }
    }

    private static bool TryReadCoordinate(
        JsonElement point, string name, out double value, out string? error)
    {
        value = 0;
        error = null;

        if (!point.TryGetProperty(name, out var element))
        {
            error = "Pickup and dropoff latitude/longitude are required.";
            return false;
        }

        // TryGetDouble rejects 1e400/overflow. The finite check keeps any
        // representation the parser might accept out of the domain layer.
        if (element.ValueKind != JsonValueKind.Number ||
            !element.TryGetDouble(out value) ||
            !double.IsFinite(value))
        {
            error = "Coordinates must be finite numbers.";
            return false;
        }

        return true;
    }

    private static IResult BadRequest(HttpContext http, string code, string message) =>
        Results.BadRequest(new ErrorEnvelope(
            code, message, RetryDirectives.DoNotRetry, null, http.TraceIdentifier));
}
